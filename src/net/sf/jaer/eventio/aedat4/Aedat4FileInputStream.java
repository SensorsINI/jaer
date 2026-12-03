package net.sf.jaer.eventio.aedat4;

import eu.seebetter.ini.chips.DavisChip;
import eu.seebetter.ini.chips.davis.DavisBaseCamera;
import eu.seebetter.ini.chips.davis.imu.IMUSample;
import java.beans.PropertyChangeListener;
import java.beans.PropertyChangeSupport;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.ProgressMonitor;
import javax.swing.SwingUtilities;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.chip.EventExtractor2D;
import net.sf.jaer.event.FramePacket;
import net.sf.jaer.event.ImuPacket;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.eventio.AEDataFile;
import net.sf.jaer.eventio.AEFileInputStream;
import net.sf.jaer.eventio.AEFileInputStream.Marks;
import net.sf.jaer.eventio.AEFileInputStreamInterface;
import net.sf.jaer.eventio.AEInputStream;
import net.sf.jaer.eventio.PlaybackSeekAbandoned;
import net.sf.jaer.eventio.RecordingChipDetector;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.graphics.ActivityJump;
import net.sf.jaer.graphics.ActivityOnset;
import ch.unizh.ini.jaer.chip.flyeye.FlyEye;
import ch.unizh.ini.jaer.chip.flyeye.FlyEyeGeometry;
import net.sf.jaer.chip.multidevice.DeviceSlot;
import net.sf.jaer.chip.multidevice.MultiDeviceAddress;
import net.sf.jaer.chip.multidevice.MultiDeviceChip;
import net.sf.jaer.stereopsis.Stereopsis;
import net.sf.jaer.eventio.aedat4.dv.CompressionType;
import net.sf.jaer.eventio.aedat4.dv.FileDataDefinition;
import net.sf.jaer.eventio.aedat4.dv.FileDataTable;
import net.sf.jaer.eventio.aedat4.dv.Frame;
import net.sf.jaer.eventio.aedat4.dv.FrameFormat;
import net.sf.jaer.eventio.aedat4.dv.IMU;
import net.sf.jaer.eventio.aedat4.dv.IMUPacket;
import net.sf.jaer.eventio.aedat4.dv.IOHeader;
import net.sf.jaer.util.EngineeringFormat;

/**
 * AEDAT-4 reader with a <b>sparse packet index</b>: file offsets, time bounds, and
 * event counts per EVTS/FRME/IMUS packet. Polarity address/timestamp arrays are
 * decoded on demand for the current playback window (not stored for the whole file).
 * <p>
 * First open prefers the trailing FileDataTable (one FlatBuffer, or an {@code FTCH}
 * directory of chunks when the table would pass 2 GiB). Falls back to a linear
 * packet scan when the table is missing or invalid. An
 * index cache under {@link net.sf.jaer.util.JaerTmpdir#aeidx()} then makes reopen
 * skip that scan.
 */
public class Aedat4FileInputStream implements AEFileInputStreamInterface {

    private static final Logger log = Logger.getLogger("net.sf.jaer");
    /**
     * v12: FlyEye dual EVTS index stores per-packet streamId.
     * Per-packet {@code numElements} stays a 32-bit field (FlatBuffers vector length).
     * The file total {@code eventCount} is a long and is not clamped.
     */
    private static final int INDEX_CACHE_VERSION = 12;
    /**
     * Largest FileDataTable a {@link ByteBuffer} can hold. A bigger trailer
     * cannot be indexed in one shot (the old 512 MiB cap rejected long files).
     */
    static final long MAX_FILE_DATA_TABLE_BYTES = Integer.MAX_VALUE - 8L;
    private static final String INDEX_CACHE_MAGIC = "JAER4IDX";
    /**
     * Sanity cap for a corrupt cache or FileDataTable, not a duration limit.
     * A 221 h IMX636 concat is about 29 million EVTS packets (~1.5 GB cache).
     * The old 10 million cap rejected that table and the cache, then decompressed
     * every packet on every open.
     */
    static final int INDEX_CACHE_MAX_PACKETS = 64_000_000;
    private static final int INDEX_CACHE_MAX_TIMELINE = 50_000_000;
    /** Sparkline uses local day/night colors only when the file is longer than this. */
    static final long DAY_NIGHT_MIN_DURATION_US = 12L * 3_600_000_000L;
    /** Local hours in {@code [DAY_START_HOUR, DAY_END_HOUR)} are daytime. */
    static final int DAY_START_HOUR = 6;
    static final int DAY_END_HOUR = 18;
    /**
     * File-dialog preview: index at most this many EVTS packets when FileDataTable
     * and the {@code *.aedat4idx} cache are missing (avoids a full linear scan).
     */
    public static final int PREVIEW_INDEX_EVTS_PACKETS = 30;
    /**
     * Max polarity events <b>packed</b> from one {@code readPacketBy*}. Same as
     * {@link AEFileInputStream#MAX_BUFFER_SIZE_EVENTS} (1 Mi events). Guards
     * OOM when on-demand decode would walk tens of millions of FlatBuffer events.
     * With playback ARS skip N, the file window may be this times {@code N+1}
     * so ConstantDuration can finish the requested dt while packing about 1 Mi.
     */
    private static final int MAX_EVENTS_PER_READ = AEFileInputStream.MAX_BUFFER_SIZE_EVENTS;
    /** Equal-time bins for the AEPlayer log event-rate sparkline (packet-table estimate). */
    private static final int EVENT_RATE_BINS = 1024;
    /**
     * Activity-jump refine walks one rise bin and the bin before it. Past this
     * many packets the window is not a seek-sized slice; keep the coarse landing.
     */
    private static final int ACTIVITY_REFINE_MAX_PACKETS = 250_000;
    /** Do not decompress a packet larger than this to look inside a long span. */
    private static final long ACTIVITY_INTERIOR_MAX_EVENTS = 2_000_000L;
    private static final int ACTIVITY_INTERIOR_MAX_SLICES = 512;
    /** Floor (Hz) so log scale stays defined for quiet bins. */
    private static final double EVENT_RATE_LOG_FLOOR_HZ = 1.0;
    /**
     * Scan FlatBuffer timestamps inside an EVTS packet when its table span is
     * at least this long (Save-As mega-packets of tens of seconds). Event-count
     * cutoffs (e.g. 16k) fire on normal Prophesee packets (~250k events / tens of ms).
     */
    private static final long TIMESLICE_SCAN_MIN_PACKET_SPAN_US = 500_000L;
    /**
     * A packet end this far past the next same-stream packet's start is a
     * timestamp reset recorded inside one EVTS row (min/max span). The sparkline
     * and the playback thumb interpolate that whole span. One second ignores
     * packet-boundary jitter.
     */
    static final long PACKET_END_OVERLAP_CLAMP_US = 1_000_000L;
    /**
     * A tail packet that starts this far before the previous packet's end is
     * dropped. The light-table concat's last EVTS packet held 114 million events
     * and a start 237 s before the previous end, so ConstantCount decompressed
     * the whole packet and then rewound.
     */
    private static final long BACKWARD_TAIL_JUMP_US = 1_000_000L;
    /**
     * Concatenated independent cameras (FlyEye, no sync cable) put a seconds-scale
     * timestamp drop in file order. USB jitter is ≪ this; a 20 ms timeslice must
     * not swallow the other camera until the 1 Mi event cap.
     */
    private static final long INDEPENDENT_CLOCK_SPLIT_US = 100_000L;
    /** Decompressed EVTS payloads kept for start/mid/end of a timeslice. */
    private static final int EVENT_PACKET_CACHE_SLOTS = 8;

    private final AEChip chip;
    private final PropertyChangeSupport support = new PropertyChangeSupport(this);
    private final TreeSet<Long> markers = new TreeSet<>();
    /** Subset of {@link #markers} written by a filter, so they can be cleared alone. */
    private final TreeSet<Long> flightMarkers = new TreeSet<>();
    /** For quick double-prev: skip marker just landed on via next/prev (see {@link #jumpToPrevMarker()}). */
    private long lastJumpTimeMs;
    private File file;
    private RandomAccessFile randomAccessFile;
    private FileChannel channel;
    private int compression = CompressionType.NONE;
    /** {@link Aedat4LossyTimeBins#SHIFT_OFF} unless infoNode has jAERLossyTimeBins. */
    private int lossyTimeShift = Aedat4LossyTimeBins.SHIFT_OFF;
    private boolean lossyCollapsePolarities;
    private ZoneId zoneId = ZoneId.systemDefault();

    /**
     * Stream IDs selected for playback. DV may mux several cameras; jAER plays one
     * EVTS stream (plus FRME/IMUS that share that camera's {@code source}).
     * Resolved from the constructor argument / infoNode during open.
     */
    private int eventStreamId = Aedat4FileOutputStream.STREAM_EVENTS;
    private int frameStreamId = Aedat4FileOutputStream.STREAM_FRAMES;
    private int imuStreamId = Aedat4FileOutputStream.STREAM_IMU;
    /** Second EVTS stream for native FlyEye-right; {@code -1} if unused. */
    private int flyEyeRightEventStreamId = -1;
    private boolean flyEyeNativePair;
    /**
     * {@link MultiDeviceChip} indexes every bound EVTS stream and packs
     * {@link MultiDeviceAddress} so one viewer merges the file.
     */
    private boolean multiDevicePlayback;
    /** Requested EVTS stream before header parse; null = first EVTS in infoNode. */
    private final Integer requestedEventStreamId;
    private String selectedSource;
    /**
     * True when file event/frame coords use DV/OpenCV (top-left). False for jAER-written
     * streams whose addresses already match live Davis packing (no extra XY flip on read).
     */
    private boolean dvOpenCvCoordinates = true;
    /**
     * Byte offset of the trailing FileDataTable, or &lt;0 if absent/pending.
     * Set in {@link #readHeaderAndResolveStreams()}.
     */
    private long dataTablePosition = -1L;
    /** Growing-file reader. Catalog replaces the FileDataTable until close. */
    private final boolean liveTail;
    private Supplier<List<Aedat4FileOutputStream.LiveCatalogEntry>> liveCatalogSource;
    private int liveCatalogApplied;
    private long liveBaseUnixUs;
    /** True until the user sets OUT. The live edge then stays the playback end. */
    private boolean liveMarkOutFollowsEnd = true;

    /** Polarity stream packets (sparse seek table). */
    private PacketRef[] eventRefs = new PacketRef[0];
    private PacketRef[] frameRefs = new PacketRef[0];
    private PacketRef[] imuRefs = new PacketRef[0];
    private long baseUnixUs;
    /** {@link Long#MIN_VALUE} until {@link #getDurationUsLong()} has run for the current packet table. */
    private long durationUsCache = Long.MIN_VALUE;
    private long eventCount;
    private long frameCount;
    private long imuSampleCount;
    /**
     * True when the sparse index covers the whole recording (cache or FileDataTable
     * or a full packet scan). False for a truncated preview scan.
     */
    private boolean indexComplete;
    /**
     * Sum of indexed on-disk packet payload sizes. {@code -1} until File Info asks.
     */
    private long cachedCompressedPayloadBytes = -1;
    /**
     * Uncompressed payload bytes when they equal the compressed sizes ({@code NONE}).
     * {@code -1} when the codec header was not read. File Info does not peek packets.
     */
    private long cachedUncompressedPayloadBytes = -1;

    /**
     * Synthetic clock when the file has frames/IMU but no polarity events.
     * Unused when {@link #eventRefs} is non-empty.
     */
    private int[] timelineTimestamps = new int[0];

    private long position;
    /**
     * Slider / jog wants the stream lock. Checked between packets so a long
     * extract returns without {@code Thread.interrupt} (that closes the channel).
     */
    private volatile boolean abandonCurrentRead;
    private long markIn;
    private long markOut = Long.MAX_VALUE;
    /**
     * When true, forward playback stops/rewinds at OUT. Cleared by a seek to or
     * past OUT so the slider can leave the marked region; re-armed by rewind or
     * when the cursor is again before OUT.
     */
    private boolean outLoopArmed = true;
    private boolean repeat;
    private boolean nonMonotonicTimeExceptionsChecked = true;
    private int currentStartTimestamp;
    /**
     * FRME/IMUS-only CountDuration playhead (relative µs). Frame index is not
     * incremented every ViewLoop frame — that ignored timeslice when dt was
     * smaller than the inter-frame gap.
     */
    private long typedPlayheadUs;
    private boolean typedPlayheadSet;
    /**
     * CountDuration playhead for FlyEye native dual EVTS. File-order event index
     * is L-packet then R-packet with the same Unix window, so a contiguous
     * {@code [start,end)} slice misses one eye until that packet is exhausted.
     */
    private long flyEyeCdPlayheadUs;
    private boolean flyEyeCdPlayheadSet;
    private long flyEyeUnixMin;
    private long flyEyeUnixMax;
    /** Last event Unix packed by {@link #extractPolarityByUnixWindow} (relative). */
    private long lastFlyEyePackedUnixUs;
    /** True when the last FlyEye slice was timestamp-merged (synced cameras). */
    private boolean flyEyeSliceMerged;
    private int flyEyeMergeLeftN;
    private int flyEyeMergeRightN;
    /** Reused per-eye accumulators for synced playback merge. */
    private final EyeAccum flyEyeLeftAccum = new EyeAccum();
    private final EyeAccum flyEyeRightAccum = new EyeAccum();
    private PacketRef[] flyEyeMergeRefs = new PacketRef[16];
    private int flyEyeMergeRefCount;
    /** Last 32-bit relative timestamp emitted (for EVENT_WRAPPED_TIME). */
    private int mostRecentEmittedTimestamp;
    private boolean haveEmittedTimestamp;
    private int timestampResetBitmask;

    private static final long SKIPPED_EVENT_WARNING_INTERVAL_MS = 1000L;
    private long lastSkippedEventWarningMs;
    private long skippedEventsSinceWarning;
    /** Steady-state read/append FINE is once per this interval; anomalies stay unthrottled. */
    private static final long PLAYBACK_FINE_INTERVAL_MS = 2000L;
    private long lastPlaybackFineLogMs;
    private int lastLoggedDecodeKey = Integer.MIN_VALUE;

    /** Typed packets for the most recent readPacketBy* time window. */
    private final List<FramePacket> pendingFrames = new ArrayList<>();
    private final List<ImuPacket> pendingImu = new ArrayList<>();
    private long lastReadT0;
    private long lastReadT1;
    private int frameCursor;
    private int imuCursor;
    private boolean loggedImuOffsetFallback;

    /** Small LRU of decompressed polarity packets (avoids start/end thrash). */
    private final int[] cachedEventPacketIndex = new int[EVENT_PACKET_CACHE_SLOTS];
    private final ByteBuffer[] cachedEventFlat = new ByteBuffer[EVENT_PACKET_CACHE_SLOTS];
    private final Aedat4PolaritySamples[] cachedPolarity = new Aedat4PolaritySamples[EVENT_PACKET_CACHE_SLOTS];
    private final int[] cachedEventPacketTick = new int[EVENT_PACKET_CACHE_SLOTS];
    private int eventPacketCacheClock;

    /** Playback bench accumulators ({@link #resetPlaybackProfile()} / {@link #formatPlaybackProfile()}). */
    private long profNsRead, profNsFindEnd, profNsTimestampAt, profNsCollect, profNsExtract, profNsDecompress;
    private long profEvents, profSlices, profDecompressMisses, profCappedSlices, profScanSlices;

    /**
     * Log10(rate)/log10(max) per equal-time bin, or {@code null}. Built from the
     * sparse packet table (no decompress).
     */
    private float[] logRelativeEventRateByTime;
    /** Log10 rate floor and ceiling used to map {@link #logRelativeEventRateByTime}. */
    private double eventRateLogMin = Double.NaN;
    private double eventRateLogMax = Double.NaN;
    /**
     * Night flag per {@link #logRelativeEventRateByTime} bin, recording-zone local
     * time. Null when the file is {@link #DAY_NIGHT_MIN_DURATION_US} or shorter.
     */
    private boolean[] eventRateBinNight;
    /**
     * True when some EVTS packets need FlatBuffer timestamp scans (inverted/zero
     * span or Save-As mega-packet). Applied per timeslice, not globally.
     */
    private boolean scanTimesliceInPacket;
    /** Count of {@link #eventRefs} that {@link #packetNeedsTimesliceScan(PacketRef)}. */
    private int timesliceScanPacketCount;
    /**
     * Playback ARS: pack every {@code skip+1}th polarity event (0 = all). Live USB
     * is unchanged. Save-As / recording must leave this at 0.
     */
    private volatile int polarityEventSkip;
    private volatile int lastPolarityEventSkip;

    public Aedat4FileInputStream(File file, AEChip chip) throws IOException {
        this(file, chip, null, null);
    }

    public Aedat4FileInputStream(File file, AEChip chip, ProgressMonitor progressMonitor) throws IOException {
        this(file, chip, progressMonitor, null);
    }

    /**
     * @param eventStreamId AEDAT-4 EVTS stream to play; {@code null} selects the first
     *        EVTS stream from {@code infoNode} (legacy files: stream 0).
     */
    public Aedat4FileInputStream(File file, AEChip chip, ProgressMonitor progressMonitor,
            Integer eventStreamId) throws IOException {
        this(file, chip, progressMonitor, eventStreamId, true);
    }

    /**
     * @param allowLinearIndexScan if false, skip a full packet scan when the
     *        FileDataTable and index cache are missing; index only
     *        {@link #PREVIEW_INDEX_EVTS_PACKETS} EVTS packets for a file-dialog preview
     */
    public Aedat4FileInputStream(File file, AEChip chip, ProgressMonitor progressMonitor,
            Integer eventStreamId, boolean allowLinearIndexScan) throws IOException {
        this(file, chip, progressMonitor, eventStreamId, allowLinearIndexScan, false);
    }

    /**
     * Second read-only channel on a file that is still being written. Packet refs
     * come from {@link Aedat4FileOutputStream#copyLiveCatalog()}, not a scan or
     * FileDataTable, and no {@code .aedat4idx} is written.
     */
    public static Aedat4FileInputStream openLiveTail(File file, AEChip chip,
            List<Aedat4FileOutputStream.LiveCatalogEntry> catalog, long baseUnixUs) throws IOException {
        Aedat4FileInputStream in = new Aedat4FileInputStream(file, chip, null, null, false, true);
        in.installLiveCatalog(baseUnixUs, catalog);
        return in;
    }

    private Aedat4FileInputStream(File file, AEChip chip, ProgressMonitor progressMonitor,
            Integer eventStreamId, boolean allowLinearIndexScan, boolean liveTail) throws IOException {
        this.liveTail = liveTail;
        this.file = file;
        this.chip = chip;
        this.requestedEventStreamId = eventStreamId;
        AEDataFile.FilenameStart named = AEDataFile.parseFilenameStart(file);
        if (named != null && named.zone != null) {
            this.zoneId = named.zone;
        }
        clearEventPacketCache();
        this.randomAccessFile = new RandomAccessFile(file, "r");
        this.channel = randomAccessFile.getChannel();
        try {
            log.fine("Aedat4FileInputStream open begin: " + file + " requestedEventStreamId=" + eventStreamId
                    + " allowLinearIndexScan=" + allowLinearIndexScan);
            readHeaderAndResolveStreams();
            log.fine("header compression=" + Aedat4Compression.nameOf(compression)
                    + " eventStreamId=" + this.eventStreamId
                    + " frameStreamId=" + this.frameStreamId
                    + " imuStreamId=" + this.imuStreamId
                    + " source=" + selectedSource
                    + " liveTail=" + liveTail);
            if (liveTail) {
                indexComplete = false;
                log.fine("live tail: catalog replaces FileDataTable and packet scan");
            } else if (!maybeLoadCachedIndex(progressMonitor)) {
                log.fine("no usable cache; indexing " + file.getName());
                indexFile(progressMonitor, allowLinearIndexScan);
                if (indexComplete) {
                    log.fine("index complete; writing cache");
                    cacheIndex(progressMonitor);
                    log.fine("cache write complete");
                } else {
                    log.fine("preview index is partial; not writing cache");
                }
            } else {
                indexComplete = true;
                log.fine("loaded index from cache");
            }
            throwIfCanceled(progressMonitor, "AEDAT-4 open");
            if (progressMonitor != null) {
                progressMonitor.setNote("Finishing open " + file.getName());
                // Do not set 100 here — ProgressMonitor closes at max before EDT playback setup.
                progressMonitor.setProgress(99);
            }
            log.fine("clearMarks / EVENT_INIT");
        } catch (IOException e) {
            log.fine("open failed: " + e);
            try {
                close();
            } catch (IOException ignore) {
                // already failing open
            }
            throw e;
        }
        clearMarks();
        if (!liveTail) {
            buildLogRelativeEventRateBins();
        }
        chooseTimesliceEstimator();
        EngineeringFormat eng = new EngineeringFormat();
        eng.setPrecision(3);
        if (liveTail) {
            log.info(String.format(
                    "Opened AEDAT-4 live tail %s (%s): dataTablePosition=%d (FileDataTable still pending)",
                    file.getName(), Aedat4Compression.nameOf(compression), dataTablePosition));
            support.firePropertyChange(AEInputStream.EVENT_INIT, null, this);
            log.fine("Aedat4FileInputStream live-tail constructor returning");
            return;
        }
        String multi = multiDeviceIndexSummary();
        log.info(String.format(
                "Opened AEDAT-4 %s (%s): stream %d%s: %s (%,d) events, %s frames, %s IMU samples, duration=%s (%d EVTS packets indexed)%s",
                file.getName(),
                Aedat4Compression.nameOf(compression),
                this.eventStreamId,
                selectedSource == null ? "" : " (" + selectedSource + ")",
                eng.format((double) eventCount).trim(),
                eventCount,
                eng.format((double) frameCount).trim(),
                eng.format((double) imuSampleCount).trim(),
                AEViewer.formatRecordingDurationUs(getDurationUsLong()),
                eventRefs.length,
                multi.isEmpty() ? "" : " | " + multi));
        support.firePropertyChange(AEInputStream.EVENT_INIT, null, this);
        log.fine("Aedat4FileInputStream constructor returning");
    }

    /** {@link Aedat4LossyTimeBins#SHIFT_OFF} when EVTS packets are DV FlatBuffers. */
    public int getLossyTimeShift() {
        return lossyTimeShift;
    }

    public boolean isLossyTimeBins() {
        return lossyTimeShift >= 0;
    }

    /** True when On and Off of one pixel share a record and order inside the bin is not kept. */
    public boolean isLossyCollapsePolarities() {
        return lossyCollapsePolarities;
    }

    /** Selected polarity stream ID after open. */
    public int getEventStreamId() {
        return eventStreamId;
    }

    public boolean isLiveTail() {
        return liveTail;
    }

    /** IOHeader {@code dataTablePosition} (pending sentinel while the writer is open). */
    public long getHeaderDataTablePosition() {
        return dataTablePosition;
    }

    /** Polarity events in the current sparse index. */
    public long getIndexedEventCount() {
        return eventCount;
    }

    /** Payload offset of indexed polarity packet {@code index}, or -1. */
    public long eventPayloadOffset(int index) {
        if (index < 0 || index >= eventRefs.length) {
            return -1L;
        }
        return eventRefs[index].payloadOffset;
    }

    public void setLiveCatalogSource(Supplier<List<Aedat4FileOutputStream.LiveCatalogEntry>> source) {
        this.liveCatalogSource = source;
    }

    /**
     * Replace the sparse index with {@code catalog}. Relative times are
     * {@code timestamp - baseUnixUs} (the writer's recording epoch).
     */
    public synchronized void installLiveCatalog(long baseUnixUs,
            List<Aedat4FileOutputStream.LiveCatalogEntry> catalog) {
        this.liveBaseUnixUs = baseUnixUs;
        this.baseUnixUs = baseUnixUs;
        this.liveCatalogApplied = 0;
        this.liveMarkOutFollowsEnd = true;
        applyLiveCatalog(catalog == null ? List.of() : catalog, true);
    }

    /**
     * Append catalog rows past the last snapshot. No {@code .aedat4idx} write.
     *
     * @return true when at least one new row was indexed
     */
    public synchronized boolean refreshLiveCatalog() {
        if (!liveTail || liveCatalogSource == null) {
            return false;
        }
        List<Aedat4FileOutputStream.LiveCatalogEntry> snap = liveCatalogSource.get();
        if (snap == null) {
            return false;
        }
        if (snap.size() < liveCatalogApplied) {
            liveCatalogApplied = 0;
            liveMarkOutFollowsEnd = true;
            return applyLiveCatalog(snap, true);
        }
        if (snap.size() == liveCatalogApplied) {
            return false;
        }
        return applyLiveCatalog(snap, false);
    }

    private boolean applyLiveCatalog(List<Aedat4FileOutputStream.LiveCatalogEntry> snap, boolean replace) {
        int from = replace ? 0 : liveCatalogApplied;
        if (from < 0 || from > snap.size()) {
            from = 0;
            replace = true;
        }
        ArrayList<PacketRef> events = new ArrayList<>();
        ArrayList<PacketRef> frames = new ArrayList<>();
        ArrayList<PacketRef> imus = new ArrayList<>();
        long cumEvents = replace ? 0 : eventCount;
        long imuElems = 0;
        for (int i = from; i < snap.size(); i++) {
            Aedat4FileOutputStream.LiveCatalogEntry d = snap.get(i);
            if (d.size < 0 || d.byteOffset < 0) {
                continue;
            }
            long tStart = d.timestampStart;
            long tEnd = d.timestampEnd;
            if (isIndexedEventStream(d.streamId)) {
                long count = Math.max(0L, d.numElements);
                events.add(new PacketRef(d.byteOffset, d.size, tStart, tEnd, count, cumEvents, 0L, d.streamId));
                cumEvents += count;
            } else if (d.streamId == frameStreamId) {
                frames.add(new PacketRef(d.byteOffset, d.size, tStart, tEnd, 1, 0));
            } else if (d.streamId == imuStreamId) {
                long count = Math.max(0L, d.numElements);
                imus.add(new PacketRef(d.byteOffset, d.size, tStart, tEnd, count, 0));
                imuElems += count;
            }
        }
        long oldPlayable = playableSize();
        int repairFrom = replace ? 1 : (eventRefs == null ? 1 : eventRefs.length);
        PacketRef[] addedEvents = null;
        if (replace) {
            eventCount = 0;
            for (PacketRef r : events) {
                eventCount += r.numElements;
            }
            frameCount = frames.size();
            imuSampleCount = imuElems;
            baseUnixUs = liveBaseUnixUs;
            eventRefs = toPlaybackRefs(events, null, null, 0, 0);
            frameRefs = toPlaybackRefs(frames, null, null, 0, 0);
            imuRefs = toPlaybackRefs(imus, null, null, 0, 0);
            addedEvents = eventRefs;
            timesliceScanPacketCount = 0;
            scanTimesliceInPacket = false;
        } else if (!events.isEmpty() || !frames.isEmpty() || !imus.isEmpty()) {
            baseUnixUs = liveBaseUnixUs;
            addedEvents = toPlaybackRefs(events, null, null, 0, 0);
            eventRefs = concatRefs(eventRefs, addedEvents);
            frameRefs = concatRefs(frameRefs, toPlaybackRefs(frames, null, null, 0, 0));
            imuRefs = concatRefs(imuRefs, toPlaybackRefs(imus, null, null, 0, 0));
            eventCount = cumEvents;
            frameCount += frames.size();
            imuSampleCount += imuElems;
        }
        liveCatalogApplied = snap.size();
        durationUsCache = Long.MIN_VALUE;
        if (liveMarkOutFollowsEnd || markOut == oldPlayable) {
            markOut = playableSize();
            liveMarkOutFollowsEnd = true;
        }
        clearEventPacketCache();
        if (eventRefs != null && eventRefs.length > repairFrom) {
            repairDiscontinuousEventSpans(repairFrom);
        }
        noteTimeslicePackets(addedEvents);
        return from < snap.size();
    }

    private static PacketRef[] concatRefs(PacketRef[] a, PacketRef[] b) {
        if (a == null || a.length == 0) {
            return b;
        }
        if (b == null || b.length == 0) {
            return a;
        }
        PacketRef[] out = new PacketRef[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    public String getSelectedSource() {
        return selectedSource;
    }

    /** Whole-file sparse index (cache, FileDataTable, or full scan), not a preview prefix. */
    public boolean isIndexComplete() {
        return indexComplete;
    }

    public boolean isScanTimesliceInPacket() {
        return scanTimesliceInPacket;
    }

    /** EVTS packets that need a FlatBuffer timestamp scan if a timeslice hits them. */
    public int getTimesliceScanPacketCount() {
        return timesliceScanPacketCount;
    }

    /**
     * Keep every {@code skip+1}th polarity event in {@link #extractPolarity}.
     * {@code 0} packs all events (default).
     */
    public void setPolarityEventSkip(int skip) {
        polarityEventSkip = Math.max(0, skip);
    }

    public int getPolarityEventSkip() {
        return polarityEventSkip;
    }

    /**
     * Skip used for the current/last {@code readPacketBy*}. Status bar reads this.
     */
    public int getLastPolarityEventSkip() {
        return lastPolarityEventSkip;
    }

    /**
     * Viewer ARS max when playing forward; 0 for Save As, reverse, recording, or no viewer (bench).
     */
    private int effectivePolarityEventSkip() {
        if (chip == null || chip.getAeViewer() == null) {
            return polarityEventSkip;
        }
        return chip.getAeViewer().playbackPolarityEventSkip();
    }

    /**
     * File-index span allowed in one timeslice. Playback ARS skip N walks
     * {@code N+1} source events per packed event, so the 1 Mi packed cap
     * corresponds to a wider file window.
     */
    private long maxSourceEventsPerRead() {
        return (long) MAX_EVENTS_PER_READ * (effectivePolarityEventSkip() + 1);
    }

    public void resetPlaybackProfile() {
        profNsRead = profNsFindEnd = profNsTimestampAt = profNsCollect = profNsExtract = profNsDecompress = 0;
        profEvents = profSlices = profDecompressMisses = profCappedSlices = profScanSlices = 0;
    }

    public String formatPlaybackProfile() {
        double ms = 1e-6;
        long n = Math.max(1L, profSlices);
        return String.format(
                "slices=%d events=%d (%.1fk/slice) capped=%d scanned=%d zstdMisses=%d%n"
                        + "  readPacketByTime  %7.1f ms  (%.2f ms/slice)%n"
                        + "    findEndByTime   %7.1f ms  (%.0f%%)%n"
                        + "    timestampAt     %7.1f ms%n"
                        + "    collectTyped    %7.1f ms%n"
                        + "    extractPolarity %7.1f ms  (%.0f%%)%n"
                        + "    ZSTD+read       %7.1f ms  (included in findEnd/extract on cache miss)",
                profSlices, profEvents, profEvents / (1000.0 * n), profCappedSlices, profScanSlices,
                profDecompressMisses,
                profNsRead * ms, profNsRead * ms / n,
                profNsFindEnd * ms, 100.0 * profNsFindEnd / Math.max(1L, profNsRead),
                profNsTimestampAt * ms,
                profNsCollect * ms,
                profNsExtract * ms, 100.0 * profNsExtract / Math.max(1L, profNsRead),
                profNsDecompress * ms);
    }

    @Override
    public boolean usesTimeMappedSlider() {
        // Live tail has no closed-file index, but the catalog timestamps are enough
        // to seek by time. Event-count seek does not line up with the time sparkline.
        if (liveTail) {
            return getDurationUsLong() > 0;
        }
        return indexComplete && getDurationUsLong() > 0;
    }

    @Override
    public float getPlaybackSliderFraction() {
        return usesTimeMappedSlider() ? getFractionalTimePosition() : getFractionalPosition();
    }

    @Override
    public void setPlaybackSliderFraction(float frac) {
        if (usesTimeMappedSlider()) {
            setFractionalTimePosition(frac);
        } else {
            setFractionalPosition(frac);
        }
    }

    @Override
    public int eventPositionToSliderValue(long eventPos, int sliderMax) {
        if (!usesTimeMappedSlider() || sliderMax <= 0) {
            return AEFileInputStreamInterface.super.eventPositionToSliderValue(eventPos, sliderMax);
        }
        long dur = getDurationUsLong();
        long n = playableSize();
        if (dur <= 0 || n <= 0) {
            return 0;
        }
        long idx = Math.max(0, Math.min(eventPos, n - 1));
        float f = (float) ((timestampApproxLong(idx) - timelineOriginUs()) / (double) dur);
        if (f < 0) {
            f = 0;
        } else if (f > 1) {
            f = 1;
        }
        return Math.round(f * sliderMax);
    }

    @Override
    public float[] getLogRelativeEventRateByTime() {
        return logRelativeEventRateByTime;
    }

    @Override
    public boolean[] getEventRateBinNight() {
        return eventRateBinNight;
    }

    /**
     * Packet-table onset inside the coarse rise bin, minus {@code leadUs}.
     * The 1024-bin sparkline only chooses which rise. Keeps {@code coarseLandingUs}
     * when the window has no sustained step.
     */
    @Override
    public long refineActivityLanding(int riseBin, float threshold, long coarseLandingUs, long leadUs) {
        long lead = leadUs > 0L ? leadUs : ActivityOnset.LEAD_US;
        long t0 = System.nanoTime();
        int nPackets = 0;
        String how = "coarse";
        try {
            float[] rates = logRelativeEventRateByTime;
            long dur = getDurationUsLong();
            if (rates == null || riseBin < 0 || riseBin >= rates.length || dur <= 0L
                    || !(eventRateLogMax > eventRateLogMin) || eventRefs == null || eventRefs.length == 0) {
                return coarseLandingUs;
            }
            long origin = timelineOriginUs();
            int quietBin = Math.max(0, riseBin - 1);
            long windowStart = ActivityJump.binEdgeUs(quietBin, origin, dur, rates.length);
            long riseStart = ActivityJump.binEdgeUs(riseBin, origin, dur, rates.length);
            long windowEnd = ActivityJump.binEdgeUs(riseBin + 1, origin, dur, rates.length);
            int begin = firstPacketAtOrAfter(windowStart);
            int stepped = 0;
            while (begin > 0 && stepped < 4096 && eventRefs[begin - 1].unixEnd > windowStart) {
                begin--;
                stepped++;
            }
            int cap = Math.min(eventRefs.length, begin + ACTIVITY_REFINE_MAX_PACKETS);
            int count = 0;
            for (int i = begin; i < cap; i++) {
                PacketRef r = eventRefs[i];
                if (r.unixStart >= windowEnd) {
                    break;
                }
                if (r.unixEnd <= windowStart || r.numElements <= 0L || r.unixEnd <= r.unixStart) {
                    continue;
                }
                count++;
            }
            if (count == 0 || count >= ACTIVITY_REFINE_MAX_PACKETS) {
                how = count >= ACTIVITY_REFINE_MAX_PACKETS ? "coarse (window too large)" : "coarse (no packets)";
                return coarseLandingUs;
            }
            long[] start = new long[count];
            long[] end = new long[count];
            long[] events = new long[count];
            int[] index = new int[count];
            int n = 0;
            for (int i = begin; i < cap && n < count; i++) {
                PacketRef r = eventRefs[i];
                if (r.unixStart >= windowEnd) {
                    break;
                }
                if (r.unixEnd <= windowStart || r.numElements <= 0L || r.unixEnd <= r.unixStart) {
                    continue;
                }
                start[n] = r.unixStart;
                end[n] = r.unixEnd;
                events[n] = r.numElements;
                index[n] = i;
                n++;
            }
            nPackets = n;
            float hot = ActivityJump.hotLevel(rates, riseBin, threshold);
            ActivityOnset.Match match = ActivityOnset.match(start, end, events, n, riseStart, windowEnd, hot,
                    eventRateLogMin, eventRateLogMax);
            long onsetUs;
            if (match != null) {
                onsetUs = match.timeUs;
                float useLevel = match.level;
                int packetIndex = packetIndexCovering(index, start, end, n, onsetUs);
                if (packetIndex >= 0) {
                    long inside = onsetInsideLongPacket(packetIndex, useLevel);
                    if (inside != Long.MIN_VALUE) {
                        onsetUs = inside;
                        how = "packet scan";
                    } else {
                        how = "packet";
                    }
                } else {
                    how = "packet";
                }
                how = String.format("%s, onset %+.2f min, floor %.2f peak %.2f level %.2f",
                        how, (onsetUs - riseStart) / 60e6, hot, match.peak, useLevel);
            } else {
                int scanned = 0;
                for (int i = 0; i < n && scanned < 4; i++) {
                    PacketRef r = eventRefs[index[i]];
                    if (r.unixEnd <= riseStart || r.unixStart >= windowEnd) {
                        continue;
                    }
                    if (r.unixEnd - r.unixStart < TIMESLICE_SCAN_MIN_PACKET_SPAN_US) {
                        continue;
                    }
                    scanned++;
                    long inside = onsetInsideLongPacket(index[i], hot);
                    if (inside != Long.MIN_VALUE && inside < windowEnd) {
                        onsetUs = inside;
                        how = "packet scan";
                        long seek = ActivityOnset.seekUs(onsetUs, origin, lead);
                        nPackets = n;
                        return seek;
                    }
                }
                return coarseLandingUs;
            }
            return ActivityOnset.seekUs(onsetUs, origin, lead);
        } catch (RuntimeException ex) {
            how = "coarse (failed)";
            log.warning("Activity jump refine failed: " + ex);
            return coarseLandingUs;
        } finally {
            log.info(String.format(
                    "Activity jump refine: %.0f ms, %d packets, bin %d, %s, lead %.0f ms",
                    (System.nanoTime() - t0) / 1e6, nPackets, riseBin, how, lead / 1e3));
        }
    }

    /** First packet whose {@code unixStart} is at or after {@code timeUs}. */
    private int firstPacketAtOrAfter(long timeUs) {
        int lo = 0;
        int hi = eventRefs.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (eventRefs[mid].unixStart < timeUs) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private static int packetIndexCovering(int[] index, long[] start, long[] end, int n, long timeUs) {
        for (int i = 0; i < n; i++) {
            if (start[i] <= timeUs && timeUs < end[i]) {
                return index[i];
            }
        }
        return -1;
    }

    /**
     * Onset inside one long packet, or {@link Long#MIN_VALUE} when the packet
     * is short, too large to decompress, or has no sustained hot slice.
     */
    private long onsetInsideLongPacket(int packetIndex, float hotLevel) {
        if (packetIndex < 0 || packetIndex >= eventRefs.length) {
            return Long.MIN_VALUE;
        }
        PacketRef ref = eventRefs[packetIndex];
        long span = ref.unixEnd - ref.unixStart;
        if (span < TIMESLICE_SCAN_MIN_PACKET_SPAN_US || ref.numElements < 2L
                || ref.numElements > ACTIVITY_INTERIOR_MAX_EVENTS) {
            return Long.MIN_VALUE;
        }
        try {
            Aedat4PolaritySamples samples;
            synchronized (this) {
                samples = polarityAt(packetIndex);
                int n = samples.length();
                if (n < 2) {
                    return Long.MIN_VALUE;
                }
                long tFirst = packetEventTimeUs(samples, ref, 0);
                long tLast = packetEventTimeUs(samples, ref, n - 1);
                if (tLast <= tFirst) {
                    return Long.MIN_VALUE;
                }
                long tMid = packetEventTimeUs(samples, ref, n / 2);
                if (tMid < tFirst || tLast < tMid) {
                    return Long.MIN_VALUE;
                }
                int slices = (int) Math.min(ACTIVITY_INTERIOR_MAX_SLICES,
                        Math.max(1L, span / ActivityOnset.FINE_US));
                int[] bound = new int[slices + 1];
                long[] ts = new long[slices + 1];
                bound[0] = 0;
                ts[0] = tFirst;
                bound[slices] = n;
                ts[slices] = tLast;
                for (int s = 1; s < slices; s++) {
                    long target = tFirst + (tLast - tFirst) * s / slices;
                    int idx = firstLocalAtOrAfter(samples, ref, target, n);
                    if (idx < 0) {
                        return Long.MIN_VALUE;
                    }
                    bound[s] = idx;
                    ts[s] = packetEventTimeUs(samples, ref, Math.min(idx, n - 1));
                    if (ts[s] < ts[s - 1]) {
                        return Long.MIN_VALUE;
                    }
                }
                for (int s = 0; s < slices; s++) {
                    long ev = 0L;
                    long dt = 0L;
                    int k = s;
                    while (k < slices && dt < ActivityOnset.SUSTAIN_US) {
                        long sliceDt = ts[k + 1] - ts[k];
                        long sliceEv = bound[k + 1] - bound[k];
                        if (sliceDt <= 0L || sliceEv < 0L) {
                            k++;
                            continue;
                        }
                        long want = ActivityOnset.SUSTAIN_US - dt;
                        if (sliceDt <= want) {
                            ev += sliceEv;
                            dt += sliceDt;
                        } else {
                            ev += sliceEv * want / sliceDt;
                            dt += want;
                        }
                        k++;
                    }
                    if (dt >= ActivityOnset.SUSTAIN_US / 2L
                            && ActivityOnset.logRel(ev, dt, eventRateLogMin, eventRateLogMax) >= hotLevel) {
                        return ts[s];
                    }
                }
            }
        } catch (IOException ex) {
            log.fine("Activity jump packet scan failed: " + ex.getMessage());
        }
        return Long.MIN_VALUE;
    }

    private long packetEventTimeUs(Aedat4PolaritySamples samples, PacketRef ref, int local) {
        if (!samples.load(local)) {
            return ref.unixStart;
        }
        return samples.timestamp - baseUnixUs + ref.wrapOffset;
    }

    /** First local index with time at or after {@code target}, or {@code length} when none. */
    private int firstLocalAtOrAfter(Aedat4PolaritySamples samples, PacketRef ref, long target, int length) {
        int lo = 0;
        int hi = length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            long t = packetEventTimeUs(samples, ref, mid);
            if (t < target) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    @Override
    public long getPositionTimestampUs() {
        if (!hasPolarity() && typedPlayheadSet) {
            return typedPlayheadUs;
        }
        if (!hasPolarity() || playableSize() == 0) {
            return getMostRecentTimestamp() & 0xffffffffL;
        }
        long index = Math.max(0, Math.min(position == 0 ? 0 : position - 1, playableSize() - 1));
        return timestampApproxLong(index);
    }

    @Override
    public long getFirstTimestampUs() {
        if (flyEyeNativePair && eventRefs.length > 0) {
            return flyEyeUnixMin;
        }
        if (hasPolarity() && eventRefs.length > 0) {
            return timelineOriginUs();
        }
        if (timelineTimestamps.length > 0) {
            return timelineTimestamps[0] & 0xffffffffL;
        }
        return getFirstTimestamp() & 0xffffffffL;
    }

    /**
     * Unwrapped end of the playable timeline. {@link #getLastTimestamp()} keeps
     * only the low 32 bits, so a merged recording longer than ~71.6 min looks
     * shorter than a mid-file slider position.
     */
    @Override
    public long getLastTimestampUs() {
        if (flyEyeNativePair && eventRefs.length > 0) {
            return flyEyeUnixMax;
        }
        if (hasPolarity() && eventRefs.length > 0) {
            return timelineOriginUs() + Math.max(0L, getDurationUsLong());
        }
        if (timelineTimestamps.length > 0) {
            return timelineTimestamps[timelineTimestamps.length - 1] & 0xffffffffL;
        }
        return getLastTimestamp() & 0xffffffffL;
    }

    public long getFrameCount() {
        return frameCount;
    }

    public long getImuSampleCount() {
        return imuSampleCount;
    }

    /**
     * Summary from the open index: event/frame/IMU counts, duration, on-disk
     * size, and the compressed payload total already stored per packet.
     * Counts are exact {@code long} values; the engineering prefix is only a reading aid.
     */
    @Override
    public String getFileInfo() {
        try {
            return buildFileInfo();
        } catch (IOException e) {
            return "File info failed: " + e.getMessage();
        }
    }

    /**
     * Same text as {@link #getFileInfo()}. Save As uses this name so an export
     * does not grow a second reader.
     */
    public String getFileInfoFromIndex() {
        return getFileInfo();
    }

    /**
     * Same text as {@link #getFileInfo()}. {@code progress} is unused; the
     * index already holds every payload size.
     */
    public String getFileInfo(ProgressMonitor progress) throws IOException {
        return buildFileInfo();
    }

    /**
     * Table rows for File → Show file info. Also produces {@link #getFileInfo()}'s
     * text via {@link Aedat4FileInfo#toSummaryText()}.
     */
    public Aedat4FileInfo snapshotFileInfo() {
        rememberCompressedPayloadBytes();
        long durationUs = getDurationUsLong();
        return Aedat4FileInfo.fromRecording(
                file == null ? null : file.getAbsolutePath(),
                compression,
                eventCount,
                frameCount,
                imuSampleCount,
                AEViewer.formatRecordingDurationUs(durationUs),
                durationUs,
                lossyTimeShift,
                lossyCollapsePolarities,
                file == null ? null : Long.valueOf(file.length()),
                cachedCompressedPayloadBytes,
                cachedUncompressedPayloadBytes,
                eventStreamId,
                selectedSource,
                eventRefs.length,
                frameRefs.length,
                imuRefs.length,
                chip == null ? null : chip.getClass().getSimpleName(),
                baseUnixUs,
                getZoneId());
    }

    private String buildFileInfo() throws IOException {
        return snapshotFileInfo().toSummaryText();
    }

    /** Payload sizes already stored on each indexed packet. No extra file read. */
    private void rememberCompressedPayloadBytes() {
        if (cachedCompressedPayloadBytes >= 0) {
            return;
        }
        long compressed = sumPayloadBytes(eventRefs) + sumPayloadBytes(frameRefs) + sumPayloadBytes(imuRefs);
        cachedCompressedPayloadBytes = compressed;
        if (compression == CompressionType.NONE) {
            cachedUncompressedPayloadBytes = compressed;
        }
    }

    private static long sumPayloadBytes(PacketRef[] refs) {
        long n = 0;
        if (refs == null) {
            return 0;
        }
        for (PacketRef r : refs) {
            if (r.payloadSize > 0) {
                n += r.payloadSize;
            }
        }
        return n;
    }

    /** FlatBuffers vector indexes are int. Saturate instead of wrapping past 2^31 events in one packet. */
    private static int saturateToInt(long v) {
        if (v > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (v < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) v;
    }

    private static void throwIfCanceled(ProgressMonitor progressMonitor, String what) throws IOException {
        if (Thread.currentThread().isInterrupted()
                || (progressMonitor != null && progressMonitor.isCanceled())) {
            throw new IOException(what + " canceled");
        }
    }

    /**
     * Appends FRME/IMUS packets that fall in the last {@code readPacketBy*}
     * time window into {@code bundle}, and updates {@link DavisBaseCamera}'s
     * latest IMU sample for the overlay.
     */
    public synchronized void appendTypedPackets(PacketBundle bundle) {
        if (bundle == null) {
            return;
        }
        final int nFrames = pendingFrames.size();
        final int nImu = pendingImu.size();
        for (FramePacket frame : pendingFrames) {
            bundle.add(frame);
        }
        for (ImuPacket imu : pendingImu) {
            bundle.add(imu);
            if (imu.getSize() > 0) {
                final IMUSample last = imu.get(imu.getSize() - 1);
                if (chip instanceof DavisBaseCamera) {
                    ((DavisBaseCamera) chip).setImuSample(last);
                } else if (chip instanceof ch.unizh.ini.jaer.chip.retina.DVXplorer dvx) {
                    dvx.setLatestImuSample(last);
                }
            }
        }
        if ((nFrames > 0 || nImu > 0) && shouldLogPlaybackFine()) {
            log.fine(String.format("AEDAT-4 appendTypedPackets window=[%d,%d] frames=%d imuPkts=%d (indexed frames=%d)",
                    lastReadT0, lastReadT1, nFrames, nImu, frameRefs.length));
        }
        pendingFrames.clear();
        pendingImu.clear();
    }

    /** True when this open selected an EVTS stream with indexed polarity packets. */
    public boolean hasEventPackets() {
        return eventStreamId >= 0 && eventRefs != null && eventRefs.length > 0;
    }

    /** True when this open selected a FRME stream with indexed frames. */
    public boolean hasFramePackets() {
        return frameStreamId >= 0 && frameRefs != null && frameRefs.length > 0;
    }

    /** True when this open selected an IMU stream with indexed samples. */
    public boolean hasImuPackets() {
        return imuStreamId >= 0 && imuRefs != null && imuRefs.length > 0;
    }

    /** FRME/IMUS waiting for {@link #appendTypedPackets(PacketBundle)} after the last read. */
    public boolean hasPendingTypedPackets() {
        return !pendingFrames.isEmpty() || !pendingImu.isEmpty();
    }

    /**
     * Frame/IMU-only playback: decode the last frame (and IMU packet) at or
     * before relative {@code t} µs. Does not step a polarity index. Used when
     * an event camera in a synced group owns the slice clock.
     */
    public synchronized AEPacketRaw latchTypedAtOrBefore(long t) throws IOException {
        ensureChannelOpen();
        pendingFrames.clear();
        pendingImu.clear();
        lastReadT0 = t;
        lastReadT1 = t;
        int fi = lastRefAtOrBefore(frameRefs, t, true);
        if (fi >= 0) {
            FramePacket decoded = decodeFrame(frameRefs[fi]);
            if (decoded != null) {
                pendingFrames.add(decoded);
            }
            frameCursor = fi;
        } else {
            frameCursor = 0;
        }
        int ii = lastRefAtOrBefore(imuRefs, t, false);
        if (ii >= 0) {
            ImuPacket decoded = decodeImu(imuRefs[ii], Long.MIN_VALUE, t);
            if (decoded != null && decoded.getSize() > 0) {
                pendingImu.add(decoded);
            }
            imuCursor = ii;
        } else {
            imuCursor = 0;
        }
        position(eventIndexNearestTimestamp(t));
        currentStartTimestamp = (int) t;
        if (!hasPolarity()) {
            typedPlayheadUs = t;
            typedPlayheadSet = true;
        }
        firePosition();
        notePositionAfterRead();
        if (shouldLogPlaybackFine()) {
            log.fine(String.format("latchTypedAtOrBefore t=%d frames=%d imu=%d",
                    t, pendingFrames.size(), pendingImu.size()));
        }
        return new AEPacketRaw(0);
    }

    /**
     * EVTS, FRME, and IMUS packets for this camera, sorted by file offset
     * (record order). Save As copies this sequence instead of reslicing.
     */
    public List<RecordedPacket> packetsInRecordOrder() {
        int n = eventRefs.length + frameRefs.length + imuRefs.length;
        ArrayList<RecordedPacket> out = new ArrayList<>(n);
        for (PacketRef r : eventRefs) {
            out.add(new RecordedPacket(RecordedPacket.Kind.EVENTS, r, r.streamId));
        }
        int frameId = frameStreamId >= 0 ? frameStreamId : Aedat4FileOutputStream.STREAM_FRAMES;
        for (PacketRef r : frameRefs) {
            out.add(new RecordedPacket(RecordedPacket.Kind.FRAME, r, frameId));
        }
        int imuId = imuStreamId >= 0 ? imuStreamId : Aedat4FileOutputStream.STREAM_IMU;
        for (PacketRef r : imuRefs) {
            out.add(new RecordedPacket(RecordedPacket.Kind.IMU, r, imuId));
        }
        out.sort(Comparator.comparingLong(p -> p.payloadOffset));
        return out;
    }

    /** Decompressed FlatBuffer payload (size-prefixed), ready to recompress on write. */
    public synchronized byte[] readUncompressedPayload(RecordedPacket packet) throws IOException {
        if (packet == null) {
            return new byte[0];
        }
        ByteBuffer bb = readPayload(refOf(packet));
        byte[] raw = new byte[bb.remaining()];
        bb.get(raw);
        return raw;
    }

    /**
     * Polarity events from one recorded EVTS packet, clipped to {@code [clipStart, clipEnd)}.
     * Does not reslice across packet boundaries.
     */
    public synchronized AEPacketRaw extractRecordedEvents(RecordedPacket packet, long clipStart, long clipEnd)
            throws IOException {
        if (packet == null || packet.kind != RecordedPacket.Kind.EVENTS) {
            return new AEPacketRaw(0);
        }
        long a = Math.max(packet.firstEventIndex, clipStart);
        long b = packet.firstEventIndex + packet.numElements;
        if (clipEnd != Long.MAX_VALUE) {
            b = Math.min(b, clipEnd);
        }
        return extractPolarity(a, b);
    }

    public FramePacket decodeRecordedFrame(RecordedPacket packet) throws IOException {
        return packet == null || packet.kind != RecordedPacket.Kind.FRAME ? null : decodeFrame(refOf(packet));
    }

    public ImuPacket decodeRecordedImu(RecordedPacket packet) throws IOException {
        return packet == null || packet.kind != RecordedPacket.Kind.IMU ? null : decodeImu(refOf(packet));
    }

    /**
     * True if this recorded packet belongs in an event-index clip {@code [start, end)}.
     * EVTS uses event indices. FRME/IMUS use timestamp overlap with that clip,
     * or are all included when the clip covers the whole file.
     */
    public boolean inEventIndexRange(RecordedPacket packet, long start, long end) {
        if (packet == null) {
            return false;
        }
        boolean wholeFile = start <= 0 && (end == Long.MAX_VALUE || (size() > 0 && end >= size()));
        if (packet.kind == RecordedPacket.Kind.EVENTS) {
            if (!wholeFile && end <= start) {
                return false;
            }
            long a = packet.firstEventIndex;
            long b = a + packet.numElements;
            if (wholeFile) {
                return true;
            }
            return a < end && b > start;
        }
        if (wholeFile) {
            return true;
        }
        if (end <= start) {
            return false;
        }
        long t0 = timestampApproxLong(start);
        long last = Math.max(start, end - 1);
        long t1 = timestampApproxLong(Math.min(last, Math.max(0L, size() - 1)));
        return packet.unixEnd >= t0 && packet.unixStart <= t1;
    }

    /**
     * True when {@code [unixStart, unixEnd]} overlaps the time of event indices
     * {@code [start, end)} on this camera. Other cameras in the same file share
     * that clock, so Save As can keep their packets for this viewer's IN/OUT.
     */
    public boolean timeOverlapsEventIndexRange(long unixStart, long unixEnd, long start, long end) {
        boolean wholeFile = start <= 0 && (end == Long.MAX_VALUE || (size() > 0 && end >= size()));
        if (wholeFile) {
            return true;
        }
        if (end <= start) {
            return false;
        }
        long t0 = timestampApproxLong(start);
        long last = Math.max(start, end - 1);
        long t1 = timestampApproxLong(Math.min(last, Math.max(0L, size() - 1)));
        return unixEnd >= t0 && unixStart <= t1;
    }

    private static PacketRef refOf(RecordedPacket packet) {
        return new PacketRef(packet.payloadOffset, packet.payloadSize, packet.unixStart, packet.unixEnd,
                packet.numElements, packet.firstEventIndex);
    }

    /**
     * One AEDAT-4 packet as stored (not a playback timeslice).
     */
    public static final class RecordedPacket {
        public enum Kind {
            EVENTS, FRAME, IMU
        }

        public final Kind kind;
        public final long payloadOffset;
        public final int payloadSize;
        public final long unixStart;
        public final long unixEnd;
        public final long numElements;
        public final long firstEventIndex;
        public final long wrapOffset;
        /** AEDAT-4 stream id (EVTS {@code 3i}, FRME {@code 3i+1}, IMUS {@code 3i+2}). */
        public final int streamId;

        RecordedPacket(Kind kind, PacketRef r, int streamId) {
            this.kind = kind;
            this.payloadOffset = r.payloadOffset;
            this.payloadSize = r.payloadSize;
            this.unixStart = r.unixStart;
            this.unixEnd = r.unixEnd;
            this.numElements = r.numElements;
            this.firstEventIndex = r.firstEventIndex;
            this.wrapOffset = r.wrapOffset;
            this.streamId = streamId;
        }

        /**
         * DV FileDataTable time (Unix µs). {@link #unixStart} is relative after
         * indexing; undo that and any 32-bit wrap so copied packets match
         * rewritten EVTS (which store Unix µs).
         */
        public long fileUnixStart(long baseUnixUs) {
            return unixStart + baseUnixUs - wrapOffset;
        }

        public long fileUnixEnd(long baseUnixUs) {
            return unixEnd + baseUnixUs - wrapOffset;
        }

        /** True when every event in this EVTS packet lies in {@code [start, end)}. */
        public boolean eventsFullyInside(long start, long end) {
            if (kind != Kind.EVENTS) {
                return false;
            }
            long a = firstEventIndex;
            long b = a + numElements;
            return a >= start && (end == Long.MAX_VALUE || b <= end);
        }
    }

    /** Reads IOHeader, resolves selected camera stream IDs from infoNode. */
    private void readHeaderAndResolveStreams() throws IOException {
        channel.position(0);
        ByteBuffer version = ByteBuffer.allocate(Aedat4FileOutputStream.VERSION_LINE.length);
        readFully(channel, version);
        if (!Arrays.equals(version.array(), Aedat4FileOutputStream.VERSION_LINE)) {
            throw new IOException(file + " is not an AEDAT-4 file");
        }
        ByteBuffer headerBytes = readSizePrefixed(channel);
        IOHeader header = IOHeader.getSizePrefixedRootAsIOHeader(headerBytes);
        compression = Aedat4Compression.clamp(header.compression());
        dataTablePosition = header.dataTablePosition();
        lossyTimeShift = Aedat4InfoNode.parseLossyTimeShiftBits(header.infoNode());
        lossyCollapsePolarities = Aedat4InfoNode.parseLossyCollapsePolarities(header.infoNode());
        resolveStreamIds(header.infoNode());
        ZoneId fromInfo = Aedat4InfoNode.parseRecordingTimeZone(header.infoNode());
        if (fromInfo != null) {
            zoneId = fromInfo;
        }
        log.info(String.format(
                "AEDAT-4 header %s: compression=%s dataTablePosition=%d timeZone=%s lossyShift=%d",
                file.getName(),
                Aedat4Compression.nameOf(compression),
                dataTablePosition,
                zoneId,
                lossyTimeShift));
    }

    /**
     * Map infoNode streams to the EVTS/FRME/IMUS IDs used for indexing.
     * Multi-camera DV files assign arbitrary IDs (e.g. 0=DAVIS EVTS, 1=DVXplorer EVTS).
     */
    private void resolveStreamIds(String infoNode) {
        eventStreamId = Aedat4FileOutputStream.STREAM_EVENTS;
        frameStreamId = Aedat4FileOutputStream.STREAM_FRAMES;
        imuStreamId = Aedat4FileOutputStream.STREAM_IMU;
        selectedSource = null;
        multiDevicePlayback = false;
        List<RecordingChipDetector.StreamHint> streams
                = RecordingChipDetector.streamsFromInfoNodeXml(infoNode);
        logAedat4InfoNodeSummary(streams);
        if (streams.isEmpty()) {
            if (requestedEventStreamId != null) {
                eventStreamId = requestedEventStreamId;
            }
            return;
        }
        List<RecordingChipDetector.StreamHint> evts = new ArrayList<>();
        for (RecordingChipDetector.StreamHint s : streams) {
            if (s.isEvents()) {
                evts.add(s);
            }
        }
        RecordingChipDetector.StreamHint chosen = null;
        if (requestedEventStreamId != null) {
            for (RecordingChipDetector.StreamHint s : evts) {
                if (s.streamId == requestedEventStreamId) {
                    chosen = s;
                    break;
                }
            }
            if (chosen == null) {
                for (RecordingChipDetector.StreamHint s : streams) {
                    if (s.streamId == requestedEventStreamId) {
                        chosen = s;
                        break;
                    }
                }
            }
            if (chosen == null) {
                log.warning("Requested AEDAT-4 event stream " + requestedEventStreamId
                        + " not in infoNode; using first EVTS stream");
            }
        }
        if (chosen == null && !evts.isEmpty()) {
            chosen = evts.get(0);
        }
        if (chosen == null) {
            chosen = streams.get(0);
        }
        eventStreamId = -1;
        frameStreamId = -1;
        imuStreamId = -1;
        selectedSource = chosen.source;
        dvOpenCvCoordinates = chosen.hasDvOpenCvCoordinates();
        if (chosen.isEvents()) {
            eventStreamId = chosen.streamId;
        } else if (chosen.isFrames()) {
            frameStreamId = chosen.streamId;
        } else if (chosen.isImu()) {
            imuStreamId = chosen.streamId;
        } else {
            eventStreamId = chosen.streamId;
        }
        if (!dvOpenCvCoordinates) {
            log.info("AEDAT-4 stream " + (eventStreamId >= 0 ? eventStreamId : frameStreamId)
                    + ": jAER coordinate space (skip DV OpenCV XY remap on read)");
        }
        for (RecordingChipDetector.StreamHint s : streams) {
            if (s.streamId == eventStreamId || s.streamId == frameStreamId || s.streamId == imuStreamId) {
                continue;
            }
            boolean sameSource = selectedSource != null && selectedSource.equals(s.source);
            if (s.isEvents() && eventStreamId < 0 && (sameSource || streams.size() <= 3)) {
                eventStreamId = s.streamId;
            } else if (s.isFrames() && (sameSource || frameStreamId < 0 && streams.size() <= 3)) {
                if (frameStreamId < 0 || sameSource) {
                    frameStreamId = s.streamId;
                }
            } else if (s.isImu() && (sameSource || imuStreamId < 0 && streams.size() <= 3)) {
                if (imuStreamId < 0 || sameSource) {
                    imuStreamId = s.streamId;
                }
            }
        }
        if (evts.size() > 1 && !(chip instanceof MultiDeviceChip)) {
            log.info(String.format(
                    "AEDAT-4 multi-camera file: playing EVTS stream %d (%s); %d EVTS streams available",
                    eventStreamId, selectedSource, evts.size()));
        }
        resolveFlyEyeNativePair(evts);
        resolveMultiDeviceStreams(evts);
    }

    /**
     * Bind every EVTS stream the open {@link MultiDeviceChip} claims and index
     * them together. Playback then uses the FlyEye unix-window reader so one
     * timeslice contains every camera, packed as {@link MultiDeviceAddress}.
     */
    private void resolveMultiDeviceStreams(List<RecordingChipDetector.StreamHint> evts) {
        multiDevicePlayback = false;
        if (flyEyeNativePair || !(chip instanceof MultiDeviceChip multi)) {
            return;
        }
        int bound = multi.bindPlaybackStreams(evts);
        if (bound <= 0) {
            return;
        }
        multiDevicePlayback = true;
        int first = multi.firstBoundStreamId();
        if (first >= 0) {
            eventStreamId = first;
        }
        StringBuilder ids = new StringBuilder();
        for (DeviceSlot slot : multi.getSlots()) {
            if (slot.getBoundStreamId() < 0) {
                continue;
            }
            if (ids.length() > 0) {
                ids.append(", ");
            }
            ids.append(slot.getId()).append('=').append(slot.getBoundStreamId());
        }
        log.info("AEDAT-4 MultiDeviceChip " + multi.getName() + " EVTS " + ids);
    }

    /**
     * FlyEye recordings store two 128×128 EVTS streams. Index both and pack
     * native {@code x} plus the stereo bit so extract can remap with live overlap.
     */
    private void resolveFlyEyeNativePair(List<RecordingChipDetector.StreamHint> evts) {
        flyEyeRightEventStreamId = -1;
        flyEyeNativePair = false;
        if (!(chip instanceof FlyEye) || evts == null || evts.size() < 2) {
            return;
        }
        List<RecordingChipDetector.StreamHint> eyes = new ArrayList<>();
        for (RecordingChipDetector.StreamHint s : evts) {
            if (RecordingChipDetector.isFlyEyeStreamSource(s.source)) {
                eyes.add(s);
            }
        }
        if (eyes.size() < 2) {
            return;
        }
        RecordingChipDetector.StreamHint left = eyes.get(0);
        RecordingChipDetector.StreamHint right = eyes.get(1);
        for (RecordingChipDetector.StreamHint s : eyes) {
            String src = s.source == null ? "" : s.source.toLowerCase();
            if (src.contains("left")) {
                left = s;
            } else if (src.contains("right")) {
                right = s;
            }
        }
        if (left.streamId == right.streamId) {
            return;
        }
        eventStreamId = left.streamId;
        flyEyeRightEventStreamId = right.streamId;
        flyEyeNativePair = true;
        selectedSource = left.source + "+" + right.source;
        log.info("AEDAT-4 FlyEye native pair EVTS " + eventStreamId + " (left) + "
                + flyEyeRightEventStreamId + " (right)");
    }

    private boolean isIndexedEventStream(int streamId) {
        return streamId == eventStreamId
                || (flyEyeNativePair && streamId == flyEyeRightEventStreamId)
                || (multiDevicePlayback && chip instanceof MultiDeviceChip multi && multi.isBoundStream(streamId));
    }

    /** One INFO line per stream so DV source / size / colorFilter are visible on open. */
    private void logAedat4InfoNodeSummary(List<RecordingChipDetector.StreamHint> streams) {
        if (streams == null || streams.isEmpty()) {
            log.info("AEDAT-4 infoNode: (no streams parsed)");
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("AEDAT-4 infoNode: ").append(streams.size()).append(" stream(s)");
        for (RecordingChipDetector.StreamHint s : streams) {
            sb.append(" | ").append(s.displayLabel());
            if (s.colorFilter != null) {
                sb.append(" colorFilter=").append(s.colorFilter);
            }
            if (s.originalModuleName != null && !s.originalModuleName.isEmpty()) {
                sb.append(" module=").append(s.originalModuleName);
            }
            if (s.originalOutputName != null && !s.originalOutputName.isEmpty()
                    && (s.source == null || !s.originalOutputName.equals(s.source))) {
                sb.append(" out=").append(s.originalOutputName);
            }
        }
        log.info(sb.toString());
    }

    /**
     * Build the sparse packet index. Prefers the trailing FileDataTable and
     * falls back to a packet scan when the table is missing or invalid.
     */
    private void indexFile(ProgressMonitor progressMonitor, boolean allowLinearScan) throws IOException {
        if (tryIndexFromFileDataTable(progressMonitor)) {
            indexComplete = true;
            return;
        }
        int maxEvts = allowLinearScan ? Integer.MAX_VALUE : PREVIEW_INDEX_EVTS_PACKETS;
        indexFileByScanningPackets(progressMonitor, maxEvts);
        indexComplete = allowLinearScan;
    }

    /**
     * Index from AEDAT-4 FileDataTable: offsets, stream IDs, element counts, and
     * timestamp bounds — no payload decompression.
     *
     * @return true if the table was used successfully
     */
    private boolean tryIndexFromFileDataTable(ProgressMonitor progressMonitor) throws IOException {
        long fileSize = channel.size();
        if (dataTablePosition < 0 || dataTablePosition >= fileSize) {
            log.fine("AEDAT-4 FileDataTable unavailable (dataTablePosition=" + dataTablePosition + ")");
            return false;
        }
        long t0 = System.currentTimeMillis();
        if (progressMonitor != null) {
            progressMonitor.setNote("Reading AEDAT-4 FileDataTable");
            progressMonitor.setProgress(5);
        }
        throwIfCanceled(progressMonitor, "AEDAT-4 FileDataTable index");
        ArrayList<PacketRef> events = new ArrayList<>();
        ArrayList<PacketRef> frames = new ArrayList<>();
        ArrayList<PacketRef> imus = new ArrayList<>();
        long[] cumEvents = {0L};
        long[] imuElems = {0L};
        int[] used = {0};
        int[] skipped = {0};
        int[] rows = {0};
        // DV and current jAER store byteOffset at the compressed payload; legacy
        // jAER stores the PacketHeader. Decided from the first row of the first chunk.
        boolean[] offsetDecided = {false};
        boolean[] offsetIsPayload = {true};
        int[] chunkIndex = {0};
        int[] chunkCount = {1};
        int[] lastPercent = {0};
        try {
            boolean ok = Aedat4FileDataIndex.forEachTable(channel, dataTablePosition, fileSize, compression,
                    new Aedat4FileDataIndex.TableConsumer() {
                        @Override
                        public void beginChunk(int index, int count) {
                            chunkIndex[0] = index;
                            chunkCount[0] = Math.max(1, count);
                            reportIndexProgress(progressMonitor, lastPercent,
                                    5 + (int) ((50L * index) / chunkCount[0]),
                                    "Reading FileDataTable chunk " + (index + 1) + " / " + count);
                        }

                        @Override
                        public void accept(ByteBuffer tableBytes) throws IOException {
                            appendFileDataTable(tableBytes, events, frames, imus, cumEvents, imuElems,
                                    used, skipped, rows, offsetDecided, offsetIsPayload, progressMonitor,
                                    chunkIndex[0], chunkCount[0], lastPercent);
                        }
                    });
            if (!ok) {
                log.warning("AEDAT-4 FileDataTable unavailable; scanning packets");
                return false;
            }
        } catch (IOException e) {
            log.warning("AEDAT-4 FileDataTable index failed; scanning packets: " + e.getMessage());
            return false;
        }
        int n = rows[0];
        if (n <= 0) {
            log.warning("AEDAT-4 FileDataTable length=" + n + " unusable; scanning packets");
            return false;
        }
        if (used[0] == 0 && n > 0) {
            // Table OK but no packets for selected streams — still a valid empty index.
            log.info("AEDAT-4 FileDataTable has " + n + " entries but none for selected streams "
                    + eventStreamId + "/" + frameStreamId + "/" + imuStreamId);
        }
        imuSampleCount = 0; // finalizeIndex will set from imus
        finalizeIndex(events, frames, imus, imuElems[0], progressMonitor, lastPercent);
        log.info(String.format(
                "Indexed AEDAT-4 %s (%s) stream %d from FileDataTable in %d ms (%d table entries, %d used, %d other-stream): %,d events in %d EVTS packets, %,d frames, %,d IMU samples",
                file.getName(), Aedat4Compression.nameOf(compression), eventStreamId,
                System.currentTimeMillis() - t0, n, used[0], skipped[0],
                eventCount, eventRefs.length, frameCount, imuSampleCount));
        return true;
    }

    /**
     * Append one decompressed FileDataTable chunk. A bad row throws so a later
     * chunk cannot leave a partial index in place.
     */
    private void appendFileDataTable(ByteBuffer tableBytes, ArrayList<PacketRef> events,
            ArrayList<PacketRef> frames, ArrayList<PacketRef> imus, long[] cumEvents, long[] imuElems,
            int[] used, int[] skipped, int[] rows, boolean[] offsetDecided, boolean[] offsetIsPayload,
            ProgressMonitor progressMonitor, int chunkIndex, int chunkCount, int[] lastPercent) throws IOException {
        if (!looksLikeFileDataTable(tableBytes)) {
            throw new IOException("AEDAT-4 FileDataTable chunk is not FTAB");
        }
        if (tableBytes.remaining() >= 4) {
            int prefix = tableBytes.getInt(tableBytes.position());
            if (prefix < 8 || prefix + 4L > tableBytes.remaining()) {
                throw new IOException("AEDAT-4 FileDataTable size prefix=" + prefix
                        + " vs buffer=" + tableBytes.remaining());
            }
        }
        final FileDataTable table;
        try {
            table = FileDataTable.getSizePrefixedRootAsFileDataTable(tableBytes);
        } catch (RuntimeException e) {
            throw new IOException("AEDAT-4 FileDataTable parse failed: " + e, e);
        }
        int n = table.tableLength();
        if (n < 0 || (long) rows[0] + n > INDEX_CACHE_MAX_PACKETS) {
            throw new IOException("AEDAT-4 FileDataTable length=" + n
                    + " unusable (running rows=" + rows[0] + ")");
        }
        FileDataDefinition def = new FileDataDefinition();
        final long dataEnd = dataTablePosition;
        for (int i = 0; i < n; i++) {
            throwIfCanceled(progressMonitor, "AEDAT-4 FileDataTable index");
            int global = rows[0] + i;
            if (progressMonitor != null && n > 0 && (i & 4095) == 0) {
                int percent = 5 + (int) ((50L * chunkIndex * n + 50L * i) / ((long) chunkCount * n));
                reportIndexProgress(progressMonitor, lastPercent, percent,
                        String.format("Reading FileDataTable (%,d rows)", global));
            }
            FileDataDefinition d = table.table(def, i);
            if (d == null) {
                throw new IOException("AEDAT-4 FileDataTable null entry at " + global);
            }
            int streamId = d.packetInfoStreamID();
            int payloadSize = d.packetInfoSize();
            long byteOffset = d.byteOffset();
            long numElements = d.numElements();
            long tStart = d.timestampStart();
            long tEnd = d.timestampEnd();
            if (payloadSize < 0 || byteOffset < 0) {
                throw new IOException(String.format(
                        "AEDAT-4 FileDataTable entry %d invalid (off=%d size=%d)",
                        global, byteOffset, payloadSize));
            }
            if (!offsetDecided[0]) {
                offsetIsPayload[0] = detectFtabOffsetIsPayload(byteOffset, streamId, payloadSize, dataEnd);
                offsetDecided[0] = true;
                log.fine("AEDAT-4 FileDataTable byteOffset points to "
                        + (offsetIsPayload[0] ? "payload (DV)" : "PacketHeader (jAER)"));
            }
            long payloadOffset = offsetIsPayload[0] ? byteOffset : byteOffset + 8L;
            if (payloadOffset + (long) payloadSize > dataEnd) {
                throw new IOException(String.format(
                        "AEDAT-4 FileDataTable entry %d out of range (off=%d payloadOff=%d size=%d dataEnd=%d)",
                        global, byteOffset, payloadOffset, payloadSize, dataEnd));
            }
            boolean known = isIndexedEventStream(streamId)
                    || streamId == frameStreamId
                    || streamId == imuStreamId;
            if (!known) {
                skipped[0]++;
                continue;
            }
            if (isIndexedEventStream(streamId)) {
                long count = Math.max(0L, numElements);
                events.add(new PacketRef(payloadOffset, payloadSize, tStart, tEnd, count, cumEvents[0], 0L, streamId));
                cumEvents[0] += count;
                used[0]++;
            } else if (streamId == frameStreamId) {
                frames.add(new PacketRef(payloadOffset, payloadSize, tStart, tEnd, 1, 0));
                used[0]++;
            } else if (streamId == imuStreamId) {
                long count = Math.max(0L, numElements);
                imus.add(new PacketRef(payloadOffset, payloadSize, tStart, tEnd, count, 0));
                imuElems[0] += count;
                used[0]++;
            }
        }
        rows[0] += n;
    }

    /**
     * FileDataTable {@code byteOffset} normally points at the compressed payload;
     * legacy jAER records the 8-byte PacketHeader. Peek the first entry to tell
     * them apart.
     */
    private boolean detectFtabOffsetIsPayload(long byteOffset, int streamId, int payloadSize, long dataEnd)
            throws IOException {
        ByteBuffer hdr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        if (byteOffset >= 8) {
            channel.position(byteOffset - 8);
            hdr.clear();
            readFully(channel, hdr);
            hdr.flip();
            if (hdr.getInt() == streamId && hdr.getInt() == payloadSize) {
                return true; // header immediately before offset → DV payload offset
            }
        }
        if (byteOffset + 8L <= dataEnd) {
            channel.position(byteOffset);
            hdr.clear();
            readFully(channel, hdr);
            hdr.flip();
            if (hdr.getInt() == streamId && hdr.getInt() == payloadSize) {
                return false; // header at offset → jAER
            }
        }
        // Geometry fallback: last packets often only fit if offset is the payload.
        return byteOffset + (long) payloadSize <= dataEnd
                && byteOffset + 8L + payloadSize > dataEnd;
    }

    /** Slow path: decompress packets to recover counts/timestamps. */
    private void indexFileByScanningPackets(ProgressMonitor progressMonitor, int maxEventPackets) throws IOException {
        ArrayList<PacketRef> events = new ArrayList<>();
        ArrayList<PacketRef> frames = new ArrayList<>();
        ArrayList<PacketRef> imus = new ArrayList<>();
        long t0 = System.currentTimeMillis();
        long cumEvents = 0;
        long imuElems = 0;

        channel.position(0);
        ByteBuffer version = ByteBuffer.allocate(Aedat4FileOutputStream.VERSION_LINE.length);
        readFully(channel, version);
        if (!Arrays.equals(version.array(), Aedat4FileOutputStream.VERSION_LINE)) {
            throw new IOException(file + " is not an AEDAT-4 file");
        }

        ByteBuffer headerBytes = readSizePrefixed(channel);
        IOHeader header = IOHeader.getSizePrefixedRootAsIOHeader(headerBytes);
        compression = Aedat4Compression.clamp(header.compression());
        long tablePos = header.dataTablePosition();
        long fileSize = channel.size();
        ByteBuffer packetHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        long scannedPackets = 0;
        long skippedOtherStreams = 0;
        if (progressMonitor != null) {
            progressMonitor.setNote("Indexing AEDAT-4 packets (stream " + eventStreamId + ")");
        }
        while (channel.position() + 8 <= fileSize) {
            throwIfCanceled(progressMonitor, "AEDAT-4 indexing");
            if (tablePos >= 0 && channel.position() >= tablePos) {
                break;
            }
            long packetOffset = channel.position();
            packetHeader.clear();
            readFully(channel, packetHeader);
            packetHeader.flip();
            int streamId = packetHeader.getInt();
            int payloadSize = packetHeader.getInt();
            long remaining = fileSize - channel.position();
            if (payloadSize < 0 || payloadSize > remaining) {
                break;
            }
            boolean known = isIndexedEventStream(streamId)
                    || streamId == frameStreamId
                    || streamId == imuStreamId;
            // tablePos may be unset (-1) or pending (-2); stop before FTAB.
            if (tablePos < 0 && !known && streamId > 64) {
                log.info(String.format(
                        "Stopping AEDAT-4 index at offset %d (streamId=%d); FileDataTable follows and IOHeader dataTablePosition=%d",
                        packetOffset, streamId, tablePos));
                break;
            }
            long payloadOffset = channel.position();
            ByteBuffer payload = ByteBuffer.allocate(payloadSize).order(ByteOrder.LITTLE_ENDIAN);
            readFully(channel, payload);
            payload.flip();
            scannedPackets++;
            if (!known) {
                skippedOtherStreams++;
                continue;
            }
            ByteBuffer flat;
            try {
                flat = maybeDecompress(payload);
            } catch (IOException ex) {
                if (tablePos < 0 && looksLikeFileDataTable(payload)) {
                    log.info("Stopping AEDAT-4 index before FileDataTable (dataTablePosition unset)");
                    break;
                }
                throw ex;
            }
            if (isIndexedEventStream(streamId)) {
                Aedat4PolaritySamples samples = Aedat4PolaritySamples.fromDecompressed(flat);
                long num = samples.length();
                long start = 0;
                long end = 0;
                if (num > 0 && samples.load(0)) {
                    start = samples.timestamp;
                    if (samples.load((int) (num - 1))) {
                        end = samples.timestamp;
                    }
                }
                events.add(new PacketRef(payloadOffset, payloadSize, start, end, num, cumEvents, 0L, streamId));
                cumEvents += num;
                if (maxEventPackets < Integer.MAX_VALUE && events.size() >= maxEventPackets) {
                    log.info("AEDAT-4 preview index stopping after " + events.size() + " EVTS packets");
                    break;
                }
            } else if (streamId == frameStreamId) {
                Frame frame = Frame.getSizePrefixedRootAsFrame(flat);
                long start = frame.timestampStartOfFrame() != 0 ? frame.timestampStartOfFrame() : frame.timestamp();
                long end = frame.timestampEndOfFrame() != 0 ? frame.timestampEndOfFrame() : start;
                frames.add(new PacketRef(payloadOffset, payloadSize, start, end, 1, 0));
            } else if (streamId == imuStreamId) {
                IMUPacket packet = IMUPacket.getSizePrefixedRootAsIMUPacket(flat);
                long num = packet.elementsLength();
                long start = 0;
                long end = 0;
                if (num > 0) {
                    start = packet.elements(0).timestamp();
                    end = packet.elements((int) (num - 1)).timestamp();
                }
                imus.add(new PacketRef(payloadOffset, payloadSize, start, end, num, 0));
                imuElems += num;
            }
            if (progressMonitor != null && fileSize > 0) {
                long denom = tablePos > 0 ? tablePos : fileSize;
                progressMonitor.setProgress((int) Math.min(89, (packetOffset * 89) / Math.max(1, denom)));
            }
        }

        finalizeIndex(events, frames, imus, imuElems, progressMonitor, new int[] {0});
        log.info(String.format(
                "Indexed AEDAT-4 %s (%s) stream %d by packet scan in %d ms (%d packets scanned, %d other-stream skipped): %,d events in %d EVTS packets, %,d frames, %,d IMU samples",
                file.getName(), Aedat4Compression.nameOf(compression), eventStreamId,
                System.currentTimeMillis() - t0, scannedPackets, skippedOtherStreams,
                eventCount, eventRefs.length, frameCount, imuSampleCount));
    }

    private void finalizeIndex(List<PacketRef> events, List<PacketRef> frames, List<PacketRef> imus,
            long imuElems, ProgressMonitor progressMonitor, int[] lastPercent) {
        frameCount = frames.size();
        eventCount = 0;
        for (PacketRef r : events) {
            eventCount += r.numElements;
        }
        imuSampleCount = imuElems;
        if (imuSampleCount == 0) {
            for (PacketRef r : imus) {
                imuSampleCount += r.numElements;
            }
        }
        if (eventCount > Integer.MAX_VALUE || imuSampleCount > Integer.MAX_VALUE) {
            log.info(String.format(
                    "AEDAT-4 counts exceed 32-bit signed max (events=%,d IMU=%,d); playback uses long indexes",
                    eventCount, imuSampleCount));
        }

        if (!events.isEmpty()) {
            baseUnixUs = events.get(0).unixStart;
        } else if (!frames.isEmpty()) {
            baseUnixUs = frames.get(0).unixStart;
        } else if (!imus.isEmpty()) {
            baseUnixUs = imus.get(0).unixStart;
        }

        reportIndexProgress(progressMonitor, lastPercent, 55, "Building playback index");
        if (events.size() >= 5_000_000) {
            log.info(String.format("Building playback index for %,d EVTS packets (event total %,d)",
                    events.size(), eventCount));
        }
        // One pass. A second and third PacketRef copy (relative times, then unwrap)
        // kept three full tables live. Six FileDataTable chunks are up to 48 million
        // packets, about 3.5 GB each, which exhausts the 10 GB heap. Packet slots stay
        // int. The event cursor is already a long when the total passes 2^31.
        eventRefs = toPlaybackRefs(events, progressMonitor, lastPercent, 55, 88);
        dropBackwardJumpTail();
        repairDiscontinuousEventSpans(1);
        frameRefs = toPlaybackRefs(frames, null, null, 0, 0);
        imuRefs = toPlaybackRefs(imus, null, null, 0, 0);
        timelineTimestamps = new int[0];
        if (eventRefs.length == 0 && (!frames.isEmpty() || !imus.isEmpty())) {
            synthesizeTimelineFromTypedStreams(frames, imus);
        }
        markOut = playableSize();
        durationUsCache = Long.MIN_VALUE;
        clearEventPacketCache();
        refreshFlyEyeUnixBounds();
        flyEyeCdPlayheadSet = false;
        syncTypedPlayheadFromPosition();
    }

    /**
     * Advance the open dialog only when the percent changes. A 47 million row
     * table must not post a Swing update on every packet.
     */
    private static void reportIndexProgress(ProgressMonitor progressMonitor, int[] lastPercent, int percent,
            String note) {
        if (progressMonitor == null || lastPercent == null) {
            return;
        }
        int clamped = Math.max(0, Math.min(89, percent));
        if (clamped <= lastPercent[0]) {
            return;
        }
        lastPercent[0] = clamped;
        progressMonitor.setNote(note);
        progressMonitor.setProgress(clamped);
    }

    private void refreshFlyEyeUnixBounds() {
        flyEyeUnixMin = 0;
        flyEyeUnixMax = 0;
        if ((!flyEyeNativePair && !multiDevicePlayback) || eventRefs.length == 0) {
            return;
        }
        long lo = eventRefs[0].unixStart;
        long hi = eventRefs[0].unixEnd;
        for (PacketRef r : eventRefs) {
            if (r.unixStart < lo) {
                lo = r.unixStart;
            }
            if (r.unixEnd > hi) {
                hi = r.unixEnd;
            }
        }
        flyEyeUnixMin = lo;
        flyEyeUnixMax = hi;
    }

    /**
     * True for inverted/zero-span packets and Save-As mega-packets (long table span).
     * Interpolation cannot place a 20 ms slice inside those packets.
     */
    private static boolean packetNeedsTimesliceScan(PacketRef r) {
        if (r == null || r.numElements <= 0) {
            return false;
        }
        long span = r.unixEnd - r.unixStart;
        return span <= 0 || span >= TIMESLICE_SCAN_MIN_PACKET_SPAN_US;
    }

    /**
     * Drop a suffix of EVTS packets whose start jumps backward by more than
     * {@link #BACKWARD_TAIL_JUMP_US}. Those packets are not on the recording
     * timeline; reading one decompresses every event in the packet.
     */
    private void dropBackwardJumpTail() {
        if (eventRefs == null || eventRefs.length < 2) {
            return;
        }
        int keep = eventRefs.length;
        while (keep >= 2) {
            PacketRef prev = eventRefs[keep - 2];
            PacketRef cur = eventRefs[keep - 1];
            long jump = cur.unixStart - prev.unixEnd;
            if (jump >= -BACKWARD_TAIL_JUMP_US) {
                break;
            }
            log.warning(String.format(
                    "AEDAT-4 dropping tail EVTS packet at event %,d: start %.3fs is %.3fs before the previous packet end (%,d events not played)",
                    cur.firstEventIndex, cur.unixStart / 1e6, (-jump) / 1e6, cur.numElements));
            keep--;
        }
        if (keep == eventRefs.length) {
            return;
        }
        eventRefs = Arrays.copyOf(eventRefs, keep);
        eventCount = 0;
        for (PacketRef r : eventRefs) {
            eventCount += r.numElements;
        }
        durationUsCache = Long.MIN_VALUE;
    }

    /**
     * Pull a packet end back to the next same-stream packet when the table end
     * runs past that start. One EVTS row that contains a timestamp reset stores
     * min at the new clock and max at the old clock; interpolating that span
     * races the thumb and paints a false quiet region on the sparkline.
     *
     * @param fromPacket first packet index whose preceding same-stream row may
     *        need the clamp (1 repairs the whole table)
     */
    private void repairDiscontinuousEventSpans(int fromPacket) {
        if (eventRefs == null || eventRefs.length < 2) {
            return;
        }
        int repaired = 0;
        int start = Math.max(1, fromPacket);
        for (int i = start; i < eventRefs.length; i++) {
            if (repairSpanBefore(i)) {
                repaired++;
            }
        }
        if (repaired > 0) {
            durationUsCache = Long.MIN_VALUE;
            log.info(String.format(
                    "AEDAT-4 clamped %d EVTS packet end(s) that ran past the next packet (timestamp reset inside the row)",
                    repaired));
        }
    }

    /**
     * End to use for interpolation when {@code nextStartUs} falls inside
     * {@code [startUs, endUs)}.
     */
    static long clampedPacketEndUs(long startUs, long endUs, long nextStartUs) {
        if (nextStartUs > startUs && endUs - nextStartUs > PACKET_END_OVERLAP_CLAMP_US) {
            return nextStartUs;
        }
        return endUs;
    }

    /** @return true when packet {@code packetIndex - same stream} had its end clamped */
    private boolean repairSpanBefore(int packetIndex) {
        PacketRef cur = eventRefs[packetIndex];
        for (int j = packetIndex - 1; j >= 0; j--) {
            PacketRef prev = eventRefs[j];
            if (prev.streamId != cur.streamId) {
                continue;
            }
            long end = clampedPacketEndUs(prev.unixStart, prev.unixEnd, cur.unixStart);
            if (end == prev.unixEnd) {
                return false;
            }
            eventRefs[j] = new PacketRef(prev.payloadOffset, prev.payloadSize, prev.unixStart, end,
                    prev.numElements, prev.firstEventIndex, prev.wrapOffset, prev.streamId);
            return true;
        }
        return false;
    }

    private boolean eventRangeNeedsTimesliceScan(long start, long exclusiveEnd) {
        if (exclusiveEnd <= start || eventRefs.length == 0) {
            return false;
        }
        int p0 = findEventPacket(start);
        int p1 = findEventPacket(exclusiveEnd - 1);
        if (p1 < p0) {
            int tmp = p0;
            p0 = p1;
            p1 = tmp;
        }
        for (int p = p0; p <= p1; p++) {
            if (packetNeedsTimesliceScan(eventRefs[p])) {
                return true;
            }
        }
        return false;
    }

    /**
     * Packet-table interpolation for timeslices. Scan is per slice, only when
     * the window intersects inverted/zero-span or mega-span packets.
     */
    private void chooseTimesliceEstimator() {
        scanTimesliceInPacket = false;
        timesliceScanPacketCount = 0;
        if (eventRefs.length == 0) {
            return;
        }
        long maxSpan = 0;
        long maxElements = 0;
        int inverted = 0;
        for (PacketRef r : eventRefs) {
            if (r.numElements <= 0) {
                continue;
            }
            if (r.numElements > maxElements) {
                maxElements = r.numElements;
            }
            if (packetNeedsTimesliceScan(r)) {
                timesliceScanPacketCount++;
            }
            long span = r.unixEnd - r.unixStart;
            if (span <= 0) {
                inverted++;
                continue;
            }
            if (span > maxSpan) {
                maxSpan = span;
            }
        }
        scanTimesliceInPacket = timesliceScanPacketCount > 0;
        if (scanTimesliceInPacket) {
            log.info(String.format(
                    "AEDAT-4 timeslice: %d/%d EVTS packets need timestamp scan when hit (inverted/zero-span=%d, maxSpan=%d us, maxEvents=%d)",
                    timesliceScanPacketCount, eventRefs.length, inverted, maxSpan, maxElements));
        }
    }

    /**
     * Count scan packets among {@code added} only. Live catalog appends must not
     * walk the packets already indexed.
     */
    private void noteTimeslicePackets(PacketRef[] added) {
        if (added == null || added.length == 0) {
            return;
        }
        int before = timesliceScanPacketCount;
        for (PacketRef r : added) {
            if (packetNeedsTimesliceScan(r)) {
                timesliceScanPacketCount++;
            }
        }
        scanTimesliceInPacket = timesliceScanPacketCount > 0;
        if (timesliceScanPacketCount != before && log.isLoggable(Level.FINE)) {
            log.fine(String.format(
                    "AEDAT-4 live tail timeslice scan packets %d -> %d (indexed EVTS %d)",
                    before, timesliceScanPacketCount, eventRefs.length));
        }
    }

    /**
     * Packet-mean event rate in equal-time bins, then log-relative to the file max.
     * Quiet bins map to 0. No file I/O.
     */
    private void buildLogRelativeEventRateBins() {
        logRelativeEventRateByTime = null;
        eventRateBinNight = null;
        eventRateLogMin = Double.NaN;
        eventRateLogMax = Double.NaN;
        if (!hasPolarity() || eventRefs.length == 0) {
            return;
        }
        long t0 = eventRefs[0].unixStart;
        long dur = getDurationUsLong();
        if (dur <= 0) {
            return;
        }
        int nBins = EVENT_RATE_BINS;
        double[] counts = new double[nBins];
        for (PacketRef r : eventRefs) {
            if (r.numElements <= 0) {
                continue;
            }
            long s = r.unixStart - t0;
            long e = r.unixEnd - t0;
            // A cassette merged while still open has no FileDataTable. Its rows
            // are timestamp 0, which after the recording epoch is before t0.
            // Clamping those onto bin 0 flattens the histogram and, when they
            // are the last rows, used to force duration to 0.
            if (e < 0) {
                continue;
            }
            if (s < 0) {
                s = 0;
            }
            if (e <= s) {
                e = s + 1;
            }
            int b0 = (int) Math.min(nBins - 1, Math.max(0, s * nBins / dur));
            int b1 = (int) Math.min(nBins - 1, Math.max(0, (e - 1) * nBins / dur));
            if (b1 < b0) {
                b1 = b0;
            }
            double perBin = r.numElements / (double) (b1 - b0 + 1);
            for (int b = b0; b <= b1; b++) {
                counts[b] += perBin;
            }
        }
        double binS = (dur * 1e-6) / nBins;
        if (binS <= 0) {
            return;
        }
        double maxHz = 0;
        double[] hz = new double[nBins];
        for (int i = 0; i < nBins; i++) {
            hz[i] = counts[i] / binS;
            if (hz[i] > maxHz) {
                maxHz = hz[i];
            }
        }
        if (maxHz <= 0) {
            log.fine("AEDAT-4 event-rate sparkline skipped: maxHz=0");
            return;
        }
        // Log-rate mapped from 5th–98th percentile so baseline activity is near zero height
        // and a few hot packets do not flatten the rest.
        int nLog = 0;
        double[] logs = new double[nBins];
        for (int i = 0; i < nBins; i++) {
            if (hz[i] > 0) {
                logs[nLog++] = Math.log10(Math.max(hz[i], EVENT_RATE_LOG_FLOOR_HZ));
            }
        }
        if (nLog == 0) {
            return;
        }
        Arrays.sort(logs, 0, nLog);
        int pLow = Math.min(nLog - 1, Math.max(0, (int) (0.05 * nLog)));
        int pHigh = Math.min(nLog - 1, Math.max(pLow + 1, (int) Math.ceil(0.98 * nLog) - 1));
        double logMin = logs[pLow];
        double logMax = logs[pHigh];
        if (logMax <= logMin) {
            logMin = 0;
            logMax = Math.log10(Math.max(maxHz, EVENT_RATE_LOG_FLOOR_HZ));
        }
        if (logMax <= logMin) {
            return;
        }
        eventRateLogMin = logMin;
        eventRateLogMax = logMax;
        double span = logMax - logMin;
        float[] out = new float[nBins];
        for (int i = 0; i < nBins; i++) {
            if (hz[i] <= 0) {
                out[i] = 0;
            } else {
                float v = (float) ((Math.log10(Math.max(hz[i], EVENT_RATE_LOG_FLOOR_HZ)) - logMin) / span);
                if (v < 0f) {
                    v = 0f;
                } else if (v > 1f) {
                    v = 1f;
                }
                out[i] = v;
            }
        }
        logRelativeEventRateByTime = out;
        eventRateBinNight = nightBinsForSpan(baseUnixUs + t0, dur, nBins, getZoneId());
        if (eventRateBinNight != null) {
            int nNight = 0;
            for (boolean night : eventRateBinNight) {
                if (night) {
                    nNight++;
                }
            }
            log.info(String.format(
                    "AEDAT-4 day/night sparkline: %d/%d bins night, zone=%s, local day %02d:00–%02d:00",
                    nNight, nBins, getZoneId(), DAY_START_HOUR, DAY_END_HOUR));
        }
        if (log.isLoggable(Level.FINE)) {
            int nz = 0;
            float minP = 1, maxP = 0;
            for (float v : out) {
                if (v > 0) {
                    nz++;
                }
                if (v < minP) {
                    minP = v;
                }
                if (v > maxP) {
                    maxP = v;
                }
            }
            log.fine(String.format(
                    "AEDAT-4 event-rate sparkline: %d bins, %d nonzero, maxHz=%.3g, logRel min=%.3f max=%.3f, packets=%d durationUs=%d",
                    out.length, nz, maxHz, minP, maxP, eventRefs.length, dur));
        }
    }

    private void synthesizeTimelineFromTypedStreams(List<PacketRef> frames, List<PacketRef> imus) {
        ArrayList<Long> marks = new ArrayList<>();
        for (PacketRef f : frames) {
            marks.add(f.unixStart + ((f.unixEnd - f.unixStart) / 2));
        }
        for (PacketRef i : imus) {
            marks.add(i.unixStart);
        }
        marks.sort(Long::compareTo);
        if (marks.isEmpty()) {
            return;
        }
        if (baseUnixUs == 0) {
            baseUnixUs = marks.get(0);
        }
        timelineTimestamps = new int[marks.size()];
        for (int i = 0; i < marks.size(); i++) {
            timelineTimestamps[i] = (int) (marks.get(i) - baseUnixUs);
        }
    }

    /**
     * One playback table: times relative to {@link #baseUnixUs}, then unwrapped.
     * <p>
     * Packet-table Unix times from a buggy writer jump backward by ~2^32 µs
     * every ~35.8 min (sign-extended camera timestamps). Add 2^32 so seeking
     * and duration use a monotonic long timeline. {@code wrapOffset} is applied
     * again when decoding individual event Unix times.
     * <p>
     * Source entries are dropped as the output is filled so the input table can
     * be collected before the output table is finished. Short recordings allocate
     * the same single array.
     */
    private PacketRef[] toPlaybackRefs(List<PacketRef> src, ProgressMonitor progressMonitor, int[] lastPercent,
            int percentFrom, int percentTo) {
        int n = src.size();
        PacketRef[] out = new PacketRef[n];
        if (n == 0) {
            return out;
        }
        boolean dropSource = src instanceof ArrayList<?>;
        long wrap = 0;
        long lastEnd = Long.MIN_VALUE;
        int wraps = 0;
        for (int i = 0; i < n; i++) {
            PacketRef s = src.get(i);
            if (dropSource) {
                src.set(i, null);
            }
            long start = s.unixStart - baseUnixUs + wrap;
            long end = s.unixEnd - baseUnixUs + wrap;
            if (end < start && start - end > TimestampUnwrapper.WRAP_DETECT_US) {
                end += TimestampUnwrapper.UINT32_US;
            }
            if (lastEnd != Long.MIN_VALUE && start < lastEnd
                    && lastEnd - start > TimestampUnwrapper.WRAP_DETECT_US) {
                wrap += TimestampUnwrapper.UINT32_US;
                start += TimestampUnwrapper.UINT32_US;
                end += TimestampUnwrapper.UINT32_US;
                wraps++;
            }
            out[i] = new PacketRef(s.payloadOffset, s.payloadSize, start, end,
                    s.numElements, s.firstEventIndex, wrap, s.streamId);
            lastEnd = end;
            if (progressMonitor != null && (i & 0xffff) == 0) {
                int percent = percentFrom + (int) (((long) (percentTo - percentFrom) * i) / n);
                reportIndexProgress(progressMonitor, lastPercent, percent,
                        String.format("Building playback index (%,d / %,d packets)", i, n));
            }
        }
        if (dropSource) {
            src.clear();
        }
        if (wraps > 0) {
            log.info(String.format(
                    "AEDAT-4 unwrapped %d 32-bit timestamp wrap(s) in packet table (duration %s s)",
                    wraps, new EngineeringFormat().format(out[out.length - 1].unixEnd * 1e-6).trim()));
        }
        return out;
    }

    private long playableSize() {
        if (eventRefs.length > 0) {
            return eventCount;
        }
        return timelineTimestamps.length;
    }

    private boolean hasPolarity() {
        return eventRefs.length > 0;
    }

    /**
     * Relative timestamp at an event index using only the sparse packet table
     * (linear interpolation within the packet). <b>No file I/O / decompress</b> —
     * safe for slider seeks and UI while ViewLoop holds the stream lock.
     * Returns a monotonic long (unwrapped); 32-bit {@link #timestampApprox}
     * truncates for the AEFileInputStreamInterface.
     */
    private long timestampApproxLong(long eventIndex) {
        if (!hasPolarity()) {
            int i = (int) Math.max(0, Math.min(eventIndex, timelineTimestamps.length - 1));
            return timelineTimestamps.length == 0 ? 0 : timelineTimestamps[i];
        }
        if (eventCount == 0 || eventRefs.length == 0) {
            return 0;
        }
        long idx = Math.max(0, Math.min(eventIndex, eventCount - 1));
        PacketRef ref = eventRefs[findEventPacket(idx)];
        if (ref.numElements <= 1 || ref.unixEnd <= ref.unixStart) {
            return ref.unixStart;
        }
        double frac = (idx - ref.firstEventIndex) / (double) (ref.numElements - 1);
        if (frac < 0) {
            frac = 0;
        } else if (frac > 1) {
            frac = 1;
        }
        return Math.round(ref.unixStart + frac * (ref.unixEnd - ref.unixStart));
    }

    private int timestampApprox(long eventIndex) {
        return (int) timestampApproxLong(eventIndex);
    }

    /** Exact timestamp via FlatBuffer (decompresses the containing EVTS packet). */
    private int timestampAt(long eventIndex) throws IOException {
        return (int) timestampAtLong(eventIndex);
    }

    /**
     * Unwrapped relative µs of one event from the FlatBuffer (same units as
     * {@code frameRefs.unixStart}). Used to attach APS/IMU to the events actually
     * extracted, not the packet-table interpolation of a Save-As mega-packet.
     */
    private long timestampAtLong(long eventIndex) throws IOException {
        long tProf = System.nanoTime();
        long ts = timestampAtLongTimed(eventIndex);
        profNsTimestampAt += System.nanoTime() - tProf;
        return ts;
    }

    private long timestampAtLongTimed(long eventIndex) throws IOException {
        if (!hasPolarity()) {
            return timestampApproxLong(eventIndex);
        }
        if (eventCount == 0) {
            return 0;
        }
        long idx = Math.max(0, Math.min(eventIndex, eventCount - 1));
        int pi = findEventPacket(idx);
        PacketRef ref = eventRefs[pi];
        int local = saturateToInt(idx - ref.firstEventIndex);
        Aedat4PolaritySamples samples = polarityAt(pi);
        if (!samples.load(local)) {
            log.warning(String.format(
                    "AEDAT-4 timestampAt local=%d out of length=%d for EVTS[%d]; using approx",
                    local, samples.length(), pi));
            return timestampApproxLong(idx);
        }
        return samples.timestamp - baseUnixUs + eventRefs[pi].wrapOffset;
    }

    /** First IMU packet at or after {@code payloadOffset} (file order). */
    private int findImuRefAtOrAfterOffset(long payloadOffset) {
        int lo = 0;
        int hi = imuRefs.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (imuRefs[mid].payloadOffset < payloadOffset) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    /** Binary search packet containing global event index. */
    private int findEventPacket(long eventIndex) {
        int lo = 0;
        int hi = eventRefs.length - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            PacketRef r = eventRefs[mid];
            long start = r.firstEventIndex;
            long end = start + r.numElements;
            if (eventIndex < start) {
                hi = mid - 1;
            } else if (eventIndex >= end) {
                lo = mid + 1;
            } else {
                return mid;
            }
        }
        return Math.max(0, Math.min(eventRefs.length - 1, lo));
    }

    private void clearEventPacketCache() {
        Arrays.fill(cachedEventPacketIndex, -1);
        Arrays.fill(cachedEventFlat, null);
        Arrays.fill(cachedPolarity, null);
        Arrays.fill(cachedEventPacketTick, 0);
        eventPacketCacheClock = 0;
    }

    private Aedat4PolaritySamples polarityAt(int packetIndex) throws IOException {
        int hit = -1;
        int empty = -1;
        int lru = 0;
        int lruTick = Integer.MAX_VALUE;
        for (int s = 0; s < EVENT_PACKET_CACHE_SLOTS; s++) {
            if (cachedEventPacketIndex[s] == packetIndex && cachedPolarity[s] != null) {
                hit = s;
                break;
            }
            if (cachedEventPacketIndex[s] < 0 && empty < 0) {
                empty = s;
            }
            if (cachedEventPacketTick[s] < lruTick) {
                lruTick = cachedEventPacketTick[s];
                lru = s;
            }
        }
        int slot;
        if (hit >= 0) {
            slot = hit;
        } else {
            slot = empty >= 0 ? empty : lru;
            long t0 = System.nanoTime();
            cachedEventFlat[slot] = readPayload(eventRefs[packetIndex]);
            cachedPolarity[slot] = Aedat4PolaritySamples.fromDecompressed(cachedEventFlat[slot]);
            profNsDecompress += System.nanoTime() - t0;
            profDecompressMisses++;
            cachedEventPacketIndex[slot] = packetIndex;
        }
        if (eventPacketCacheClock == Integer.MAX_VALUE) {
            Arrays.fill(cachedEventPacketTick, 0);
            eventPacketCacheClock = 0;
        }
        cachedEventPacketTick[slot] = ++eventPacketCacheClock;
        return cachedPolarity[slot];
    }

    private AEPacketRaw extractPolarity(long startIdx, long endIdx) throws IOException {
        long tProf = System.nanoTime();
        AEPacketRaw pkt = extractPolarityTimed(startIdx, endIdx);
        profNsExtract += System.nanoTime() - tProf;
        return pkt;
    }

    private AEPacketRaw extractPolarityTimed(long startIdx, long endIdx) throws IOException {
        if (!hasPolarity() || startIdx >= endIdx) {
            return new AEPacketRaw(0);
        }
        endIdx = Math.min(endIdx, eventCount);
        startIdx = Math.max(0, startIdx);
        if (startIdx >= endIdx) {
            return new AEPacketRaw(0);
        }
        final int stride = effectivePolarityEventSkip() + 1;
        lastPolarityEventSkip = stride - 1;
        long span = endIdx - startIdx;
        int estimated = (int) Math.min(Integer.MAX_VALUE, (span + stride - 1) / stride);
        IntGrow addresses = new IntGrow(estimated);
        IntGrow timestamps = new IntGrow(estimated);
        int skipped = 0;
        long i = startIdx;
        while (i < endIdx) {
            throwIfReadAbandoned();
            int pi = findEventPacket(i);
            PacketRef ref = eventRefs[pi];
            Aedat4PolaritySamples packet = polarityAt(pi);
            int local = saturateToInt(i - ref.firstEventIndex);
            int localEnd = saturateToInt(Math.min(ref.numElements, endIdx - ref.firstEventIndex));
            int packetElements = packet.length();
            if (localEnd > packetElements) {
                log.warning(String.format(
                        "AEDAT-4 extract: localEnd=%d > length=%d on EVTS[%d] (index says n=%d); clamping",
                        localEnd, packetElements, pi, ref.numElements));
                localEnd = packetElements;
            }
            int mis = (int) ((ref.firstEventIndex + local - startIdx) % stride);
            int j = local + (mis == 0 ? 0 : stride - mis);
            for (; j < localEnd; j += stride) {
                if (!packet.load(j)) {
                    skipped++;
                    continue;
                }
                int address = packAddress(packet.x, packet.y, packet.type, ref);
                if (address < 0) {
                    skipped++;
                    continue; // Davis out-of-range
                }
                addresses.add(address);
                int ts32 = emitRelativeTimestamp(packet.timestamp, ref);
                timestamps.add(ts32);
            }
            i = ref.firstEventIndex + Math.max(localEnd, local + 1);
            if (localEnd <= local) {
                // Avoid infinite loop if packet metadata disagrees with FlatBuffer length.
                log.warning("AEDAT-4 extract: no progress in EVTS[" + pi + "], advancing past packet");
                i = ref.firstEventIndex + ref.numElements;
            }
        }
        if (skipped > 0) {
            skippedEventsSinceWarning += skipped;
            long now = System.currentTimeMillis();
            if (now - lastSkippedEventWarningMs >= SKIPPED_EVENT_WARNING_INTERVAL_MS) {
                log.warning(String.format(
                        "AEDAT-4 extractPolarity [%,d,%,d) skipped %d events this slice, %,d since last notice (null/out-of-range)",
                        startIdx, endIdx, skipped, skippedEventsSinceWarning));
                lastSkippedEventWarningMs = now;
                skippedEventsSinceWarning = 0;
            }
        }
        return new AEPacketRaw(addresses.toArray(), timestamps.toArray());
    }

    /**
     * Pack polarity events whose relative Unix time lies in {@code [t0, t1)} from
     * every indexed EVTS packet (both FlyEye eyes). File-order index is not time order.
     * <p>
     * Synced cameras ({@link FlyEye#isElectricallyTimestampSynced()}) are merged by
     * timestamp, matching live {@code FlyEyeHardwareInterface.mergePolarity}.
     * Independent clocks stay in file order: merge-by-time would need unbounded hold-back.
     */
    private AEPacketRaw extractPolarityByUnixWindow(long t0, long t1, int maxPacked) throws IOException {
        lastFlyEyePackedUnixUs = t0;
        flyEyeSliceMerged = false;
        if (!hasPolarity() || t1 <= t0 || maxPacked <= 0) {
            return new AEPacketRaw(0);
        }
        if (flyEyePlaybackMergeByTime()) {
            return extractPolarityByUnixWindowMerged(t0, t1, maxPacked);
        }
        final int stride = effectivePolarityEventSkip() + 1;
        lastPolarityEventSkip = stride - 1;
        IntGrow addresses = new IntGrow(Math.min(maxPacked, 4096));
        IntGrow timestamps = new IntGrow(Math.min(maxPacked, 4096));
        int packed = 0;
        int kept = 0;
        int skipped = 0;
        for (int pi = 0; pi < eventRefs.length && packed < maxPacked; pi++) {
            throwIfReadAbandoned();
            PacketRef ref = eventRefs[pi];
            if (ref.numElements <= 0) {
                continue;
            }
            if (ref.unixEnd < t0 || ref.unixStart >= t1) {
                continue;
            }
            Aedat4PolaritySamples packet = polarityAt(pi);
            int nEl = packet.length();
            for (int j = 0; j < nEl && packed < maxPacked; j++) {
                if (!packet.load(j)) {
                    skipped++;
                    continue;
                }
                long ts = packet.timestamp - baseUnixUs + ref.wrapOffset;
                if (ts < t0 || ts >= t1) {
                    continue;
                }
                if ((kept++ % stride) != 0) {
                    continue;
                }
                int address = packAddress(packet.x, packet.y, packet.type, ref);
                if (address < 0) {
                    skipped++;
                    continue;
                }
                addresses.add(address);
                timestamps.add(emitRelativeTimestamp(packet.timestamp, ref));
                lastFlyEyePackedUnixUs = ts;
                packed++;
            }
        }
        if (skipped > 0) {
            skippedEventsSinceWarning += skipped;
            long now = System.currentTimeMillis();
            if (now - lastSkippedEventWarningMs >= SKIPPED_EVENT_WARNING_INTERVAL_MS) {
                log.warning(String.format(
                        "AEDAT-4 extractPolarityByUnixWindow [%d,%d) skipped %d events this slice, %,d since last notice",
                        t0, t1, skipped, skippedEventsSinceWarning));
                lastSkippedEventWarningMs = now;
                skippedEventsSinceWarning = 0;
            }
        }
        return new AEPacketRaw(addresses.toArray(), timestamps.toArray());
    }

    /** Synced FlyEye: left and right timestamps in this slice are comparable. */
    private boolean flyEyePlaybackMergeByTime() {
        return flyEyeNativePair && chip instanceof FlyEye fly && fly.isElectricallyTimestampSynced();
    }

    /**
     * Same window as {@link #extractPolarityByUnixWindow}, but each eye is collected
     * in file order and the two sequences are merged by relative timestamp.
     * Each eye is capped at {@code maxPacked} earliest kept events; the earliest
     * {@code maxPacked} of the union lie inside those two prefixes.
     */
    private AEPacketRaw extractPolarityByUnixWindowMerged(long t0, long t1, int maxPacked) throws IOException {
        flyEyeSliceMerged = true;
        final int stride = effectivePolarityEventSkip() + 1;
        lastPolarityEventSkip = stride - 1;
        EyeAccum left = flyEyeLeftAccum;
        EyeAccum right = flyEyeRightAccum;
        left.clear();
        right.clear();
        flyEyeMergeRefCount = 0;
        int kept = 0;
        int skipped = 0;
        for (int pi = 0; pi < eventRefs.length; pi++) {
            throwIfReadAbandoned();
            if (left.n >= maxPacked && right.n >= maxPacked) {
                break;
            }
            PacketRef ref = eventRefs[pi];
            if (ref.numElements <= 0 || ref.unixEnd < t0 || ref.unixStart >= t1) {
                continue;
            }
            boolean rightEye = ref.streamId == flyEyeRightEventStreamId;
            EyeAccum dest = rightEye ? right : left;
            int refIndex = rememberMergeRef(ref);
            Aedat4PolaritySamples packet = polarityAt(pi);
            int nEl = packet.length();
            for (int j = 0; j < nEl; j++) {
                if (dest.n >= maxPacked) {
                    break;
                }
                if (!packet.load(j)) {
                    skipped++;
                    continue;
                }
                long relTs = packet.timestamp - baseUnixUs + ref.wrapOffset;
                if (relTs < t0 || relTs >= t1) {
                    continue;
                }
                if ((kept++ % stride) != 0) {
                    continue;
                }
                int address = packAddress(packet.x, packet.y, packet.type, ref);
                if (address < 0) {
                    skipped++;
                    continue;
                }
                dest.add(address, relTs, packet.timestamp, refIndex);
            }
        }
        ensureEyeTimeOrdered(left);
        ensureEyeTimeOrdered(right);
        IntGrow addresses = new IntGrow(Math.min(maxPacked, left.n + right.n));
        IntGrow timestamps = new IntGrow(Math.min(maxPacked, left.n + right.n));
        int iL = 0;
        int iR = 0;
        int packed = 0;
        while (packed < maxPacked && (iL < left.n || iR < right.n)) {
            boolean takeLeft;
            if (iL >= left.n) {
                takeLeft = false;
            } else if (iR >= right.n) {
                takeLeft = true;
            } else {
                takeLeft = left.relTs[iL] <= right.relTs[iR];
            }
            EyeAccum src = takeLeft ? left : right;
            int i = takeLeft ? iL++ : iR++;
            addresses.add(src.address[i]);
            timestamps.add(emitRelativeTimestamp(src.fileUnixUs[i], flyEyeMergeRefs[src.refIndex[i]]));
            lastFlyEyePackedUnixUs = src.relTs[i];
            packed++;
        }
        if (skipped > 0) {
            notePolaritySkipped(t0, t1, skipped, "extractPolarityByUnixWindow");
        }
        flyEyeMergeLeftN = left.n;
        flyEyeMergeRightN = right.n;
        return new AEPacketRaw(addresses.toArray(), timestamps.toArray());
    }

    private int rememberMergeRef(PacketRef ref) {
        if (flyEyeMergeRefCount == flyEyeMergeRefs.length) {
            flyEyeMergeRefs = Arrays.copyOf(flyEyeMergeRefs, flyEyeMergeRefs.length * 2);
        }
        flyEyeMergeRefs[flyEyeMergeRefCount] = ref;
        return flyEyeMergeRefCount++;
    }

    /** File order per eye is normally time order. Sort only if a packet boundary rewinds that eye. */
    private static void ensureEyeTimeOrdered(EyeAccum eye) {
        for (int i = 1; i < eye.n; i++) {
            if (eye.relTs[i] < eye.relTs[i - 1]) {
                sortEyeByTime(eye);
                return;
            }
        }
    }

    private static void sortEyeByTime(EyeAccum eye) {
        Integer[] idx = new Integer[eye.n];
        for (int i = 0; i < eye.n; i++) {
            idx[i] = i;
        }
        Arrays.sort(idx, (a, b) -> Long.compare(eye.relTs[a], eye.relTs[b]));
        int[] address = Arrays.copyOf(eye.address, eye.n);
        long[] relTs = Arrays.copyOf(eye.relTs, eye.n);
        long[] fileUnixUs = Arrays.copyOf(eye.fileUnixUs, eye.n);
        int[] refIndex = Arrays.copyOf(eye.refIndex, eye.n);
        for (int i = 0; i < eye.n; i++) {
            int s = idx[i];
            eye.address[i] = address[s];
            eye.relTs[i] = relTs[s];
            eye.fileUnixUs[i] = fileUnixUs[s];
            eye.refIndex[i] = refIndex[s];
        }
    }

    private void notePolaritySkipped(long t0, long t1, int skipped, String where) {
        skippedEventsSinceWarning += skipped;
        long now = System.currentTimeMillis();
        if (now - lastSkippedEventWarningMs >= SKIPPED_EVENT_WARNING_INTERVAL_MS) {
            log.warning(String.format(
                    "AEDAT-4 %s [%d,%d) skipped %d events this slice, %,d since last notice",
                    where, t0, t1, skipped, skippedEventsSinceWarning));
            lastSkippedEventWarningMs = now;
            skippedEventsSinceWarning = 0;
        }
    }

    /** Packet-table estimate of how many events have relative Unix {@code < t}. */
    private long eventCountBeforeTime(long t) {
        if (!hasPolarity() || eventRefs.length == 0) {
            return 0;
        }
        long n = 0;
        for (PacketRef r : eventRefs) {
            if (r.numElements <= 0) {
                continue;
            }
            if (r.unixEnd < t) {
                n += r.numElements;
                continue;
            }
            if (r.unixStart >= t || r.unixEnd <= r.unixStart) {
                continue;
            }
            double frac = (t - (double) r.unixStart) / (double) (r.unixEnd - r.unixStart);
            if (frac < 0) {
                frac = 0;
            } else if (frac > 1) {
                frac = 1;
            }
            n += Math.round(frac * r.numElements);
        }
        if (n < 0) {
            return 0;
        }
        return Math.min(eventCount, n);
    }

    private void syncFlyEyeCdPlayheadFromPositionIfNeeded() {
        if (flyEyeCdPlayheadSet) {
            return;
        }
        if (!hasPolarity() || eventRefs.length == 0) {
            flyEyeCdPlayheadUs = 0;
            flyEyeCdPlayheadSet = true;
            return;
        }
        if (position >= eventCount) {
            flyEyeCdPlayheadUs = flyEyeUnixMax + 1;
        } else {
            flyEyeCdPlayheadUs = timestampApproxLong(position);
        }
        flyEyeCdPlayheadSet = true;
    }

    private void applyFlyEyeCdPlayheadToPosition(long t) {
        long n = playableSize();
        if (n <= 0) {
            position = 0;
            return;
        }
        long idx = eventCountBeforeTime(t);
        if (idx < 0) {
            idx = 0;
        } else if (idx > n) {
            idx = n;
        }
        position = idx;
    }

    private AEPacketRaw readFlyEyeNativePairByTime(int dt, long pos0, long tRead, long limitOut)
            throws IOException {
        syncFlyEyeCdPlayheadFromPositionIfNeeded();
        boolean forwards = dt > 0;
        long tFirst = flyEyeUnixMin;
        long tLast = flyEyeUnixMax;
        if (outLoopArmed && isMarkOutSet() && limitOut < playableSize() && limitOut > 0) {
            tLast = Math.min(tLast, timestampApproxLong(limitOut - 1));
        }
        if (forwards) {
            if (flyEyeCdPlayheadUs > tLast) {
                throw new EOFException();
            }
            long t0 = flyEyeCdPlayheadUs;
            long t1 = t0 + dt;
            if (t1 <= t0) {
                t1 = t0 + 1;
            }
            if (t1 > tLast + 1) {
                t1 = tLast + 1;
            }
            int maxPacked = MAX_EVENTS_PER_READ;
            long tEx = System.nanoTime();
            AEPacketRaw pkt = extractPolarityByUnixWindow(t0, t1, maxPacked);
            profNsExtract += System.nanoTime() - tEx;
            boolean capped = pkt.getNumEvents() >= maxPacked;
            if (capped) {
                flyEyeCdPlayheadUs = lastFlyEyePackedUnixUs + 1;
                profCappedSlices++;
            } else {
                flyEyeCdPlayheadUs = t1;
            }
            currentStartTimestamp = (int) t0;
            applyFlyEyeCdPlayheadToPosition(flyEyeCdPlayheadUs);
            collectTypedForWindow(t0, Math.max(t0, flyEyeCdPlayheadUs - 1));
            firePosition();
            notePositionAfterRead();
            profSlices++;
            profEvents += pkt.getNumEvents();
            profNsRead += System.nanoTime() - tRead;
            String pairLabel = multiDevicePlayback ? "MultiDevice" : "FlyEye-pair";
            logPlaybackRead("readPacketByTime " + pairLabel + " dt=%d pos %d->%d packed=%d t=%d..%d%s%s",
                    dt, pos0, position, pkt.getNumEvents(), t0, flyEyeCdPlayheadUs,
                    capped ? " capped" : "",
                    flyEyeSliceMerged ? " merged L=" + flyEyeMergeLeftN + " R=" + flyEyeMergeRightN : "");
            return pkt;
        }
        if (flyEyeCdPlayheadUs <= tFirst) {
            throw new EOFException("reached start of file");
        }
        long t1 = flyEyeCdPlayheadUs;
        long t0 = t1 + dt;
        if (t0 < tFirst) {
            t0 = tFirst;
        }
        int maxPacked = MAX_EVENTS_PER_READ;
        long tEx = System.nanoTime();
        AEPacketRaw pkt = extractPolarityByUnixWindow(t0, t1, maxPacked);
        profNsExtract += System.nanoTime() - tEx;
        boolean capped = pkt.getNumEvents() >= maxPacked;
        if (capped) {
            flyEyeCdPlayheadUs = lastFlyEyePackedUnixUs;
            if (flyEyeCdPlayheadUs >= t1) {
                flyEyeCdPlayheadUs = t1 - 1;
            }
            profCappedSlices++;
        } else {
            flyEyeCdPlayheadUs = t0;
        }
        currentStartTimestamp = (int) flyEyeCdPlayheadUs;
        applyFlyEyeCdPlayheadToPosition(flyEyeCdPlayheadUs);
        collectTypedForWindow(flyEyeCdPlayheadUs, t1);
        firePosition();
        notePositionAfterRead();
        String pairLabel = multiDevicePlayback ? "MultiDevice" : "FlyEye-pair";
        logPlaybackRead("readPacketByTime " + pairLabel + " dt=%d (back) pos %d->%d packed=%d t=%d..%d%s%s",
                dt, pos0, position, pkt.getNumEvents(), flyEyeCdPlayheadUs, t1,
                capped ? " capped" : "",
                flyEyeSliceMerged ? " merged L=" + flyEyeMergeLeftN + " R=" + flyEyeMergeRightN : "");
        return pkt;
    }

    /**
     * ConstantCount / AreaEventCount for a multi-camera index. Takes the next
     * {@code n} events by packet time, not by file-order index, and stops at the
     * armed OUT time.
     */
    private AEPacketRaw readFlyEyeNativePairByCount(int n) throws IOException {
        syncFlyEyeCdPlayheadFromPositionIfNeeded();
        boolean forwards = n > 0;
        int want = Math.min(Math.abs(n), MAX_EVENTS_PER_READ);
        if (want < 1) {
            want = 1;
        }
        long tFirst = flyEyeUnixMin;
        long tLast = flyEyeUnixMax;
        long limitOut = forwardReadLimit();
        if (outLoopArmed && isMarkOutSet() && limitOut < playableSize() && limitOut > 0) {
            tLast = Math.min(tLast, timestampApproxLong(Math.max(0, limitOut - 1)));
        }
        long pos0 = position;
        if (forwards) {
            if (flyEyeCdPlayheadUs > tLast) {
                throw new EOFException();
            }
            long t0 = flyEyeCdPlayheadUs;
            long t1 = timeAfterEventCount(t0, want, tLast);
            if (t1 <= t0) {
                t1 = Math.min(tLast + 1, t0 + 1);
            }
            AEPacketRaw pkt = extractPolarityByUnixWindow(t0, t1, MAX_EVENTS_PER_READ);
            boolean capped = pkt.getNumEvents() >= MAX_EVENTS_PER_READ;
            if (capped) {
                flyEyeCdPlayheadUs = lastFlyEyePackedUnixUs + 1;
                profCappedSlices++;
            } else {
                flyEyeCdPlayheadUs = t1;
            }
            if (flyEyeCdPlayheadUs <= t0) {
                flyEyeCdPlayheadUs = t0 + 1;
            }
            currentStartTimestamp = (int) t0;
            applyFlyEyeCdPlayheadToPosition(flyEyeCdPlayheadUs);
            collectTypedForWindow(t0, Math.max(t0, flyEyeCdPlayheadUs - 1));
            firePosition();
            notePositionAfterRead();
            String pairLabel = multiDevicePlayback ? "MultiDevice" : "FlyEye";
            logPlaybackRead("readPacketByNumber " + pairLabel + " n=%d pos %d->%d packed=%d t=%d..%d%s",
                    n, pos0, position, pkt.getNumEvents(), t0, flyEyeCdPlayheadUs, capped ? " capped" : "");
            return pkt;
        }
        if (flyEyeCdPlayheadUs <= tFirst) {
            throw new EOFException("reached start of file");
        }
        long t1 = flyEyeCdPlayheadUs;
        long t0 = timeBeforeEventCount(t1, want, tFirst);
        if (t0 >= t1) {
            t0 = Math.max(tFirst, t1 - 1);
        }
        AEPacketRaw pkt = extractPolarityByUnixWindow(t0, t1, MAX_EVENTS_PER_READ);
        boolean capped = pkt.getNumEvents() >= MAX_EVENTS_PER_READ;
        if (capped) {
            flyEyeCdPlayheadUs = lastFlyEyePackedUnixUs;
            if (flyEyeCdPlayheadUs >= t1) {
                flyEyeCdPlayheadUs = t1 - 1;
            }
            profCappedSlices++;
        } else {
            flyEyeCdPlayheadUs = t0;
        }
        if (flyEyeCdPlayheadUs >= t1) {
            flyEyeCdPlayheadUs = t1 - 1;
        }
        currentStartTimestamp = (int) flyEyeCdPlayheadUs;
        applyFlyEyeCdPlayheadToPosition(flyEyeCdPlayheadUs);
        collectTypedForWindow(flyEyeCdPlayheadUs, t1);
        firePosition();
        notePositionAfterRead();
        String pairLabel = multiDevicePlayback ? "MultiDevice" : "FlyEye";
        logPlaybackRead("readPacketByNumber " + pairLabel + " n=%d (back) pos %d->%d packed=%d t=%d..%d%s",
                n, pos0, position, pkt.getNumEvents(), flyEyeCdPlayheadUs, t1, capped ? " capped" : "");
        return pkt;
    }

    /**
     * Exclusive end of about {@code count} events at or after {@code t0}, not past
     * {@code tLast}. Times inside a packet are interpolated.
     */
    private long timeAfterEventCount(long t0, int count, long tLast) {
        long need = Math.max(1, count);
        long seen = 0;
        for (PacketRef r : eventRefs) {
            if (r.numElements <= 0 || r.unixEnd < t0 || r.unixStart > tLast) {
                continue;
            }
            if (r.unixEnd <= r.unixStart) {
                if (r.unixStart < t0) {
                    continue;
                }
                if (seen + r.numElements >= need) {
                    return Math.min(tLast + 1, r.unixStart + 1);
                }
                seen += r.numElements;
                continue;
            }
            long from = Math.max(r.unixStart, t0);
            long to = Math.min(r.unixEnd, tLast);
            if (to < from) {
                continue;
            }
            double span = (double) (r.unixEnd - r.unixStart);
            long inPacket = Math.max(0, Math.round(((to - r.unixStart) / span - (from - r.unixStart) / span) * r.numElements));
            if (inPacket <= 0) {
                continue;
            }
            if (seen + inPacket >= need) {
                double take = (need - seen) / (double) inPacket;
                long hit = from + Math.round(take * (to - from));
                if (hit <= t0) {
                    hit = t0 + 1;
                }
                return Math.min(tLast + 1, hit);
            }
            seen += inPacket;
        }
        return tLast + 1;
    }

    /** Inclusive start of about {@code count} events before {@code t1}, not before {@code tFirst}. */
    private long timeBeforeEventCount(long t1, int count, long tFirst) {
        long total = 0;
        for (PacketRef r : eventRefs) {
            total += eventsInTimeRange(r, tFirst, t1 - 1);
        }
        long skip = total - Math.max(1, count);
        if (skip <= 0) {
            return tFirst;
        }
        long seen = 0;
        for (PacketRef r : eventRefs) {
            long inPacket = eventsInTimeRange(r, tFirst, t1 - 1);
            if (inPacket <= 0) {
                continue;
            }
            if (seen + inPacket >= skip) {
                if (r.unixEnd <= r.unixStart) {
                    return Math.max(tFirst, r.unixStart);
                }
                long from = Math.max(r.unixStart, tFirst);
                long to = Math.min(r.unixEnd, t1 - 1);
                double take = (skip - seen) / (double) inPacket;
                long hit = from + Math.round(take * Math.max(0, to - from));
                return Math.max(tFirst, Math.min(hit, t1 - 1));
            }
            seen += inPacket;
        }
        return tFirst;
    }

    /** Interpolated event count with timestamp in {@code [fromUs, toUs]} inclusive. */
    private static long eventsInTimeRange(PacketRef r, long fromUs, long toUs) {
        if (r == null || r.numElements <= 0 || toUs < fromUs || r.unixEnd < fromUs || r.unixStart > toUs) {
            return 0;
        }
        if (r.unixEnd <= r.unixStart) {
            return r.unixStart >= fromUs && r.unixStart <= toUs ? r.numElements : 0;
        }
        long from = Math.max(r.unixStart, fromUs);
        long to = Math.min(r.unixEnd, toUs);
        if (to < from) {
            return 0;
        }
        double span = (double) (r.unixEnd - r.unixStart);
        long n = Math.round(((to - r.unixStart) / span - (from - r.unixStart) / span) * r.numElements);
        return Math.max(0, n);
    }


    /**
     * File Unix µs → 32-bit relative timestamp, applying packet wrapOffset and
     * firing {@link AEInputStream#EVENT_WRAPPED_TIME} on signed 32-bit wrap
     * (same as {@code AEFileInputStream} bigWrap, for Info clock correction).
     */
    private int emitRelativeTimestamp(long fileUnixUs, PacketRef ref) {
        long unwrappedUnix = fileUnixUs + ref.wrapOffset;
        long rawStart = ref.unixStart + baseUnixUs - ref.wrapOffset;
        if (fileUnixUs < rawStart && rawStart - fileUnixUs > TimestampUnwrapper.WRAP_DETECT_US) {
            unwrappedUnix += TimestampUnwrapper.UINT32_US;
        }
        int ts32 = (int) (unwrappedUnix - baseUnixUs);
        if (haveEmittedTimestamp && TimestampUnwrapper.isSignedWrapForward(mostRecentEmittedTimestamp, ts32)) {
            support.firePropertyChange(AEInputStream.EVENT_WRAPPED_TIME, mostRecentEmittedTimestamp, ts32);
        }
        haveEmittedTimestamp = true;
        mostRecentEmittedTimestamp = ts32;
        return ts32;
    }

    private int packAddress(int x, int y, int type, PacketRef ref) {
        if (multiDevicePlayback && chip instanceof MultiDeviceChip multi && ref != null) {
            int source = multi.sourceForStream(ref.streamId);
            if (source < 0) {
                return -1;
            }
            DeviceSlot slot = multi.slotBySource((byte) source);
            if (slot == null || slot.getChild() == null) {
                return -1;
            }
            int sx = slot.getChild().getSizeX();
            int sy = slot.getChild().getSizeY();
            int py = y;
            if (dvOpenCvCoordinates && sy > 1) {
                py = sy - 1 - y;
            }
            if (x < 0 || py < 0 || x >= sx || py >= sy) {
                return -1;
            }
            return MultiDeviceAddress.pack(x, py, type, source);
        }
        if (flyEyeNativePair) {
            boolean right = ref != null && ref.streamId == flyEyeRightEventStreamId;
            if (x >= FlyEyeGeometry.NATIVE_W || y >= FlyEyeGeometry.NATIVE_H) {
                return -1;
            }
            int polBit = type == 1 ? 0 : 1;
            int addrX = FlyEyeGeometry.NATIVE_W - 1 - x;
            int addr = (addrX << 1) | (y << 8) | polBit;
            if (right) {
                addr |= Stereopsis.MASK_RIGHT_ADDR;
            }
            return addr;
        }
        EventExtractor2D extractor = chip != null ? chip.getEventExtractor() : null;
        final boolean useDavisPacking = chip instanceof DavisChip;
        int sx1 = chip == null ? 0 : chip.getSizeX() - 1;
        if (useDavisPacking) {
            final int sy = chip == null ? 0 : chip.getSizeY();
            if (x > sx1 || y >= sy) {
                return -1;
            }
            // DavisEventExtractor.extractBundleTyped always sets e.x = sx1 - addrX
            // (USB typed demux writes the same unflipped display X into PacketBundle).
            // Pack addrX = sx1 - fileX so playback restores fileX.
            final int px = sx1 - x;
            // Y: DV/OpenCV is top-left → flip into jAER bottom-origin. jAER-written
            // files already store display Y — leave as-is.
            final int py = dvOpenCvCoordinates ? (sy - 1 - y) : y;
            return DavisChip.ADDRESS_TYPE_DVS
                    | ((px & 0x3ff) << DavisChip.XSHIFT)
                    | ((py & 0x1ff) << DavisChip.YSHIFT)
                    | ((type & 1) << DavisChip.POLSHIFT);
        }
        if (extractor != null) {
            // getAddressFromCell expects jAER display Y (bottom origin), the inverse of
            // extractPacket. DV/OpenCV files store top-left Y — convert first. jAER-written
            // files already store display Y (same as Davis).
            int py = y;
            if (dvOpenCvCoordinates) {
                final int sy = chip.getSizeY();
                if (sy > 1) {
                    py = sy - 1 - y;
                }
            }
            return extractor.getAddressFromCell(x, py, type);
        }
        return (x & 0xffff) | ((y & 0xffff) << 16) | (type << 31);
    }

    private void collectTypedForWindow(long t0, long t1) throws IOException {
        collectTypedForWindow(t0, t1, -1, -1);
    }

    private void collectTypedForWindow(long t0, long t1, long eventStart, long eventEnd) throws IOException {
        pendingFrames.clear();
        pendingImu.clear();
        // Backward jog/seek can move earlier than the last window — rewind typed cursors.
        if (t0 < lastReadT0) {
            frameCursor = 0;
            imuCursor = 0;
        }
        lastReadT0 = t0;
        lastReadT1 = t1;
        while (frameCursor < frameRefs.length && frameRefs[frameCursor].unixEnd < t0) {
            frameCursor++;
        }
        int fi = frameCursor;
        while (fi < frameRefs.length && frameRefs[fi].unixStart <= t1) {
            if (frameRefs[fi].unixEnd >= t0) {
                FramePacket decoded = decodeFrame(frameRefs[fi]);
                pendingFrames.add(decoded);
                if (decoded.isEmpty() && log.isLoggable(Level.FINE)) {
                    log.fine(String.format(
                            "AEDAT-4 collectTyped empty frameRef[%d] relTs=[%d,%d] -> %s",
                            fi, frameRefs[fi].unixStart, frameRefs[fi].unixEnd, decoded));
                }
            }
            fi++;
        }
        while (imuCursor < imuRefs.length && packetHi(imuRefs[imuCursor]) < t0) {
            imuCursor++;
        }
        int ii = imuCursor;
        int afterWindow = 0;
        while (ii < imuRefs.length) {
            PacketRef r = imuRefs[ii];
            long lo = packetLo(r);
            long hi = packetHi(r);
            if (lo <= t1 && hi >= t0) {
                ImuPacket decoded = decodeImu(r, t0, t1);
                if (decoded.getSize() > 0) {
                    pendingImu.add(decoded);
                }
                afterWindow = 0;
            } else if (lo > t1) {
                afterWindow++;
                if (afterWindow >= 8) {
                    break;
                }
            }
            ii++;
        }
        if (pendingImu.isEmpty() && eventStart >= 0 && eventEnd > eventStart
                && Aedat4FileOutputStream.imuHostStamped(chip)) {
            collectImuByEventFileRange(eventStart, eventEnd);
        }
        if (!hasPolarity()) {
            holdLastTypedAtOrBefore(t1);
        }
    }

    /** Last packet with start (or hi time) ≤ {@code t}. Refs are file order; times are usually monotonic. */
    private static int lastRefAtOrBefore(PacketRef[] refs, long t, boolean useStart) {
        int last = -1;
        if (refs == null) {
            return -1;
        }
        for (int i = 0; i < refs.length; i++) {
            long ts = useStart ? refs[i].unixStart : packetHi(refs[i]);
            if (ts <= t) {
                last = i;
            }
        }
        return last;
    }

    /** Polarity-free timeslice with no overlapping FRME/IMUS: keep the last packet at or before {@code t}. */
    private void holdLastTypedAtOrBefore(long t) throws IOException {
        if (pendingFrames.isEmpty()) {
            int fi = lastRefAtOrBefore(frameRefs, t, true);
            if (fi >= 0) {
                FramePacket decoded = decodeFrame(frameRefs[fi]);
                if (decoded != null) {
                    pendingFrames.add(decoded);
                }
            }
        }
        if (pendingImu.isEmpty()) {
            int ii = lastRefAtOrBefore(imuRefs, t, false);
            if (ii >= 0) {
                ImuPacket decoded = decodeImu(imuRefs[ii], Long.MIN_VALUE, t);
                if (decoded != null && decoded.getSize() > 0) {
                    pendingImu.add(decoded);
                }
            }
        }
    }

    private static long packetLo(PacketRef r) {
        return Math.min(r.unixStart, r.unixEnd);
    }

    private static long packetHi(PacketRef r) {
        return Math.max(r.unixStart, r.unixEnd);
    }

    /**
     * Mini/Micro host-clock IMU that still does not overlap DVS after record-time
     * rebase: attach IMU packets written beside the EVTS packets (ViewLoop writes
     * polarity then IMU each slice). Not used for Davis — those clocks already
     * share 1 µs ticks; file-order attach poisons Steadicam dt.
     */
    private void collectImuByEventFileRange(long eventStart, long eventEnd) throws IOException {
        if (eventRefs.length == 0 || imuRefs.length == 0 || eventEnd <= eventStart) {
            return;
        }
        int p0 = findEventPacket(eventStart);
        int p1 = findEventPacket(eventEnd - 1);
        long off0 = eventRefs[p0].payloadOffset;
        long off1;
        if (p1 + 1 < eventRefs.length) {
            off1 = eventRefs[p1 + 1].payloadOffset;
        } else {
            off1 = Long.MAX_VALUE;
        }
        int added = 0;
        int i = findImuRefAtOrAfterOffset(off0);
        while (i < imuRefs.length && imuRefs[i].payloadOffset < off1) {
            pendingImu.add(decodeImu(imuRefs[i]));
            added++;
            i++;
        }
        if (added > 0 && !loggedImuOffsetFallback) {
            loggedImuOffsetFallback = true;
            log.info(String.format(
                    "AEDAT-4 Mini/Micro IMU timestamps do not overlap DVS; attaching %d IMU packet(s) by file order so overlay/Steadicam still see gyros",
                    added));
        }
    }

    private FramePacket decodeFrame(PacketRef ref) throws IOException {
        ByteBuffer payload = readPayload(ref);
        Frame frame = Frame.getSizePrefixedRootAsFrame(payload);
        int w = frame.sizeX() & 0xffff;
        int h = frame.sizeY() & 0xffff;
        if (w <= 0 || h <= 0) {
            w = chip != null ? chip.getSizeX() : 0;
            h = chip != null ? chip.getSizeY() : 0;
        }
        final int nbytes = frame.pixelsLength();
        final byte fmt = frame.format();
        final FrameLayout layout = resolveFrameLayout(fmt, w, h, nbytes);
        FramePacket out = new FramePacket(w, h, layout.colorMode);
        out.setTimestampStartUs(ref.unixStart);
        out.setTimestampEndUs(ref.unixEnd);
        out.setExposureUs((int) Math.min(Integer.MAX_VALUE, Math.max(0, frame.exposure())));
        out.setSource(frame.source());
        short[] pixels = out.getPixels();
        final int ch = layout.channels;
        final int srcStride = w * ch * (layout.u16 ? 2 : 1);
        // DV/OpenCV: y=0 at top. jAER Davis pixmap: y=0 at bottom — flip while copying.
        // jAER-written frames are already bottom-origin; copy without Y remap.
        for (int y = 0; y < h; y++) {
            final int srcY = dvOpenCvCoordinates ? (h - 1 - y) : y;
            final int srcRow = srcY * srcStride;
            final int dstRow = y * w * ch;
            for (int x = 0; x < w; x++) {
                final int srcPix = srcRow + x * ch * (layout.u16 ? 2 : 1);
                final int dstPix = dstRow + x * ch;
                if (layout.u16) {
                    for (int c = 0; c < ch; c++) {
                        final int o = srcPix + c * 2;
                        if (o + 1 >= nbytes) {
                            break;
                        }
                        int lo = frame.pixels(o) & 0xff;
                        int hi = frame.pixels(o + 1) & 0xff;
                        pixels[dstPix + c] = (short) (lo | (hi << 8));
                    }
                } else {
                    for (int c = 0; c < ch; c++) {
                        final int o = srcPix + c;
                        if (o >= nbytes) {
                            break;
                        }
                        // Expand 8-bit to jAER's 16-bit-ish APS range (same as mono 8U path).
                        pixels[dstPix + c] = (short) ((frame.pixels(o) & 0xff) << 8);
                    }
                }
                // OpenCV C3/C4 is BGR(A); FramePacket RGB stores R,G,B(,A).
                if (layout.opencvBgr && ch >= 3) {
                    short b = pixels[dstPix];
                    short r = pixels[dstPix + 2];
                    pixels[dstPix] = r;
                    pixels[dstPix + 2] = b;
                }
            }
        }
        int decodeKey = (fmt & 0xff) ^ (w << 8) ^ (h << 20) ^ nbytes ^ (layout.colorMode.ordinal() << 4)
                ^ (layout.u16 ? 1 : 0) ^ (layout.opencvBgr ? 2 : 0) ^ (dvOpenCvCoordinates ? 4 : 0);
        if (decodeKey != lastLoggedDecodeKey && log.isLoggable(Level.FINE)) {
            lastLoggedDecodeKey = decodeKey;
            log.fine(String.format(
                    "AEDAT-4 decodeFrame fmt=%d %dx%d nbytes=%d -> %s u16=%s bgr=%s dvOpenCv=%s",
                    fmt & 0xff, w, h, nbytes, layout.colorMode, layout.u16, layout.opencvBgr, dvOpenCvCoordinates));
        }
        return out;
    }

    /**
     * Maps DV {@link FrameFormat} (+ nbytes fallback) to {@link FramePacket} layout.
     * OpenCV multi-channel frames are BGR(A) in the file.
     */
    private static FrameLayout resolveFrameLayout(byte fmt, int w, int h, int nbytes) {
        final int n = Math.max(0, w) * Math.max(0, h);
        switch (fmt) {
            case FrameFormat.OPENCV_8U_C3:
                return new FrameLayout(FramePacket.ColorMode.RGB, 3, false, true);
            case FrameFormat.OPENCV_16U_C3:
                return new FrameLayout(FramePacket.ColorMode.RGB, 3, true, true);
            case FrameFormat.OPENCV_8U_C4:
                return new FrameLayout(FramePacket.ColorMode.RGBA, 4, false, true);
            case FrameFormat.OPENCV_16U_C4:
                return new FrameLayout(FramePacket.ColorMode.RGBA, 4, true, true);
            case FrameFormat.OPENCV_16U_C1:
                return new FrameLayout(FramePacket.ColorMode.GRAYSCALE, 1, true, false);
            case FrameFormat.OPENCV_8U_C1:
                return new FrameLayout(FramePacket.ColorMode.GRAYSCALE, 1, false, false);
            default:
                break;
        }
        // Infer from payload size when format is missing/unknown (do not treat C3 as u16 C1).
        if (n > 0) {
            if (nbytes == n * 3) {
                return new FrameLayout(FramePacket.ColorMode.RGB, 3, false, true);
            }
            if (nbytes == n * 6) {
                return new FrameLayout(FramePacket.ColorMode.RGB, 3, true, true);
            }
            if (nbytes == n * 4) {
                return new FrameLayout(FramePacket.ColorMode.RGBA, 4, false, true);
            }
            if (nbytes == n * 8) {
                return new FrameLayout(FramePacket.ColorMode.RGBA, 4, true, true);
            }
            if (nbytes >= n * 2) {
                return new FrameLayout(FramePacket.ColorMode.GRAYSCALE, 1, true, false);
            }
        }
        return new FrameLayout(FramePacket.ColorMode.GRAYSCALE, 1, false, false);
    }

    private static final class FrameLayout {
        final FramePacket.ColorMode colorMode;
        final int channels;
        final boolean u16;
        final boolean opencvBgr;

        FrameLayout(FramePacket.ColorMode colorMode, int channels, boolean u16, boolean opencvBgr) {
            this.colorMode = colorMode;
            this.channels = channels;
            this.u16 = u16;
            this.opencvBgr = opencvBgr;
        }
    }

    private ImuPacket decodeImu(PacketRef ref) throws IOException {
        return decodeImu(ref, Long.MIN_VALUE, Long.MAX_VALUE);
    }

    /**
     * @param t0 inclusive relative-µs window start; {@link Long#MIN_VALUE} keeps all
     * @param t1 inclusive relative-µs window end; {@link Long#MAX_VALUE} keeps all
     */
    private ImuPacket decodeImu(PacketRef ref, long t0, long t1) throws IOException {
        ByteBuffer payload = readPayload(ref);
        IMUPacket packet = IMUPacket.getSizePrefixedRootAsIMUPacket(payload);
        int n = packet.elementsLength();
        ImuPacket out = new ImuPacket(Math.max(ImuPacket.DEFAULT_CAPACITY, n));
        for (int i = 0; i < n; i++) {
            IMU imu = packet.elements(i);
            int ts = (int) (imu.timestamp() - baseUnixUs + ref.wrapOffset);
            if ((long) ts < t0 || (long) ts > t1) {
                continue;
            }
            IMUSample sample = out.nextOutput();
            sample.setFromPhysicalUnits(ts,
                    imu.accelerometerX(), imu.accelerometerY(), imu.accelerometerZ(),
                    imu.gyroscopeX(), imu.gyroscopeY(), imu.gyroscopeZ(),
                    imu.temperature());
        }
        return out;
    }

    private ByteBuffer maybeDecompress(ByteBuffer payload) throws IOException {
        if (compression == CompressionType.NONE) {
            return payload;
        }
        byte[] raw = new byte[payload.remaining()];
        int pos = payload.position();
        payload.get(raw);
        payload.position(pos);
        byte[] flat = Aedat4Compression.decompress(raw, compression);
        return ByteBuffer.wrap(flat).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** True if buffer looks like a size-prefixed or bare FileDataTable ("FTAB") FlatBuffer. */
    private static boolean looksLikeFileDataTable(ByteBuffer payload) {
        int p = payload.position();
        int n = payload.remaining();
        if (n >= 4) {
            if (payload.get(p) == 'F' && payload.get(p + 1) == 'T'
                    && payload.get(p + 2) == 'A' && payload.get(p + 3) == 'B') {
                return true;
            }
        }
        if (n >= 12) {
            if (payload.get(p + 8) == 'F' && payload.get(p + 9) == 'T'
                    && payload.get(p + 10) == 'A' && payload.get(p + 11) == 'B') {
                return true;
            }
        }
        return false;
    }

    private ByteBuffer readPayload(PacketRef ref) throws IOException {
        ensureChannelOpen();
        ByteBuffer payload = ByteBuffer.allocate(ref.payloadSize).order(ByteOrder.LITTLE_ENDIAN);
        try {
            channel.position(ref.payloadOffset);
            readFully(channel, payload);
        } catch (ClosedChannelException e) {
            ensureChannelOpen();
            channel.position(ref.payloadOffset);
            readFully(channel, payload);
        }
        payload.flip();
        return maybeDecompress(payload);
    }

    /**
     * Reopen FileChannel if a ViewLoop interrupt closed it
     * ({@link java.nio.channels.ClosedByInterruptException}). Index remains valid.
     */
    private synchronized void ensureChannelOpen() throws IOException {
        if (channel != null && channel.isOpen()) {
            return;
        }
        if (file == null) {
            throw new IOException("AEDAT-4 channel closed and file is null");
        }
        log.info("Reopening AEDAT-4 FileChannel after close/interrupt: " + file.getName());
        if (randomAccessFile != null) {
            try {
                randomAccessFile.close();
            } catch (IOException ignore) {
            }
        }
        randomAccessFile = new RandomAccessFile(file, "r");
        channel = randomAccessFile.getChannel();
        clearEventPacketCache();
    }

    private static ByteBuffer readSizePrefixed(FileChannel channel) throws IOException {
        ByteBuffer sizeBuffer = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        readFully(channel, sizeBuffer);
        sizeBuffer.flip();
        int size = sizeBuffer.getInt();
        if (size < 0) {
            throw new IOException("Negative FlatBuffer size prefix " + size);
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
                throw new EOFException();
            }
        }
    }

    private String indexCacheFileName() {
        return String.format("%s.%d.%d.s%s.aedat4idx",
                file.getName(), file.length(), file.lastModified(), indexStreamToken());
    }

    /**
     * One-camera and FlyEye keys stay {@code 0--1} and {@code left-right}.
     * A {@link MultiDeviceChip} lists every bound EVTS id ({@code m0+3}) so a
     * cache built for stream 0 alone is not reused for the tiled viewer.
     */
    private String indexStreamToken() {
        if (multiDevicePlayback && chip instanceof MultiDeviceChip multi) {
            StringBuilder sb = new StringBuilder("m");
            boolean any = false;
            for (DeviceSlot slot : multi.getSlots()) {
                int id = slot.getBoundStreamId();
                if (id < 0) {
                    continue;
                }
                if (any) {
                    sb.append('+');
                }
                any = true;
                sb.append(id);
            }
            if (any) {
                return sb.toString();
            }
        }
        return eventStreamId + "-" + flyEyeRightEventStreamId;
    }

    /** Per-slot event counts after the index is loaded. Empty when this open is one camera. */
    private String multiDeviceIndexSummary() {
        if (!multiDevicePlayback || !(chip instanceof MultiDeviceChip multi) || eventRefs == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (DeviceSlot slot : multi.getSlots()) {
            int id = slot.getBoundStreamId();
            if (id < 0) {
                continue;
            }
            long events = 0;
            int packets = 0;
            for (PacketRef ref : eventRefs) {
                if (ref.streamId == id) {
                    packets++;
                    events += ref.numElements;
                }
            }
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(slot.getId()).append(" stream ").append(id).append(": ");
            sb.append(String.format("%,d events in %d packets", events, packets));
            if (packets == 0) {
                sb.append(" (none indexed)");
                log.warning("AEDAT-4 MultiDeviceChip " + multi.getName()
                        + " slot " + slot.getId() + " stream " + id + " has no indexed EVTS packets");
            }
        }
        return sb.toString();
    }

    private File indexCacheFile() {
        return net.sf.jaer.util.JaerTmpdir.aeidxFile(indexCacheFileName());
    }

    /** Prefer {@code jaer/aeidx}; then {@code jaer/}; then the system-temp root. */
    private File resolveIndexCacheFile() {
        return net.sf.jaer.util.JaerTmpdir.resolveAeidx(indexCacheFileName());
    }

    private boolean maybeLoadCachedIndex(ProgressMonitor progressMonitor) throws IOException {
        File cache = resolveIndexCacheFile();
        if (!cache.isFile() || !cache.canRead() || cache.length() == 0) {
            return false;
        }
        long t0 = System.currentTimeMillis();
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(cache), 1 << 20))) {
            if (!INDEX_CACHE_MAGIC.equals(in.readUTF()) || in.readInt() != INDEX_CACHE_VERSION) {
                log.info("AEDAT-4 index cache version mismatch, rebuilding: " + cache);
                return false;
            }
            if (in.readLong() != file.length() || in.readLong() != file.lastModified()) {
                log.info("AEDAT-4 index cache stale, rebuilding: " + cache);
                return false;
            }
            if (in.readInt() != eventStreamId) {
                log.info("AEDAT-4 index cache for different event stream, rebuilding: " + cache);
                return false;
            }
            if (progressMonitor != null) {
                progressMonitor.setNote("Reading cached AEDAT-4 index");
                progressMonitor.setProgress(1);
            }
            baseUnixUs = in.readLong();
            eventCount = in.readLong();
            frameCount = in.readLong();
            imuSampleCount = in.readLong();
            int nTimeline = in.readInt();
            if (nTimeline < 0 || nTimeline > INDEX_CACHE_MAX_TIMELINE) {
                log.warning("AEDAT-4 index cache bad timeline length=" + nTimeline + ", rebuilding");
                return false;
            }
            timelineTimestamps = new int[nTimeline];
            for (int i = 0; i < nTimeline; i++) {
                timelineTimestamps[i] = in.readInt();
            }
            eventRefs = readEventRefs(in, progressMonitor);
            dropBackwardJumpTail();
            repairDiscontinuousEventSpans(1);
            frameRefs = readRefs(in);
            imuRefs = readRefs(in);
            markOut = playableSize();
            durationUsCache = Long.MIN_VALUE;
            clearEventPacketCache();
            refreshFlyEyeUnixBounds();
            flyEyeCdPlayheadSet = false;
            syncTypedPlayheadFromPosition();
            log.info(String.format(
                    "Loaded sparse AEDAT-4 index from %s in %d ms (stream %d: %,d events in %d packets, %,d frames, %,d IMU, %.1f KB)",
                    cache.getName(), System.currentTimeMillis() - t0, eventStreamId,
                    eventCount, eventRefs.length, frameCount, imuSampleCount, cache.length() / 1024.0));
            return true;
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().contains("canceled")) {
                throw e;
            }
            log.warning("Could not load AEDAT-4 index cache, rebuilding: " + e);
            return false;
        } catch (Exception e) {
            log.warning("Could not load AEDAT-4 index cache, rebuilding: " + e);
            return false;
        }
    }

    private void cacheIndex(ProgressMonitor progressMonitor) throws IOException {
        File cache = indexCacheFile();
        if (progressMonitor != null) {
            progressMonitor.setNote("Writing AEDAT-4 index cache");
            progressMonitor.setProgress(90);
        }
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(cache), 1 << 20))) {
            out.writeUTF(INDEX_CACHE_MAGIC);
            out.writeInt(INDEX_CACHE_VERSION);
            out.writeLong(file.length());
            out.writeLong(file.lastModified());
            out.writeInt(eventStreamId);
            out.writeLong(baseUnixUs);
            out.writeLong(eventCount);
            out.writeLong(frameCount);
            out.writeLong(imuSampleCount);
            out.writeInt(timelineTimestamps.length);
            for (int t : timelineTimestamps) {
                out.writeInt(t);
            }
            writeEventRefs(out, eventRefs);
            writeRefs(out, frameRefs);
            writeRefs(out, imuRefs);
            out.flush();
            log.info(String.format("Cached sparse AEDAT-4 index (%s) to %s (%.1f KB)",
                    file.getName(), cache.getAbsolutePath(), cache.length() / 1024.0));
        } catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().contains("canceled")) {
                if (!cache.delete() && cache.exists()) {
                    log.warning("Could not delete partial AEDAT-4 index cache " + cache);
                }
                throw e;
            }
            log.warning("Could not cache AEDAT-4 index: " + e);
        } catch (Exception e) {
            log.warning("Could not cache AEDAT-4 index: " + e);
        }
    }

    private static PacketRef[] readEventRefs(DataInputStream in, ProgressMonitor progressMonitor) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > INDEX_CACHE_MAX_PACKETS) {
            throw new IOException("bad event packet count " + n);
        }
        if (progressMonitor != null) {
            progressMonitor.setNote(String.format("Reading cached AEDAT-4 index (%,d packets)", n));
            progressMonitor.setProgress(2);
        }
        PacketRef[] refs = new PacketRef[n];
        for (int i = 0; i < n; i++) {
            refs[i] = new PacketRef(in.readLong(), in.readInt(), in.readLong(), in.readLong(),
                    in.readInt() & 0xffffffffL, in.readLong(), in.readLong(), in.readInt());
            if (progressMonitor != null && (i & 0x3ffff) == 0) {
                progressMonitor.setProgress(2 + (int) Math.min(70, (i * 70L) / Math.max(1, n)));
            }
        }
        return refs;
    }

    /**
     * Per-bin night flags for a sparkline that starts at {@code startUnixUs} and
     * lasts {@code durationUs}. Null when the span does not exceed 12 hours.
     * Bin {@code i} is classified by its center, in {@code zone}.
     */
    static boolean[] nightBinsForSpan(long startUnixUs, long durationUs, int nBins, ZoneId zone) {
        if (durationUs <= DAY_NIGHT_MIN_DURATION_US || nBins <= 0 || zone == null) {
            return null;
        }
        boolean[] night = new boolean[nBins];
        for (int i = 0; i < nBins; i++) {
            long center = startUnixUs + (durationUs * (2L * i + 1)) / (2L * nBins);
            night[i] = localHourIsNight(center, zone);
        }
        return night;
    }

    /** Local hour outside 06:00–18:00. */
    static boolean localHourIsNight(long unixUs, ZoneId zone) {
        long sec = Math.floorDiv(unixUs, 1_000_000L);
        int nano = (int) (Math.floorMod(unixUs, 1_000_000L) * 1000L);
        int hour = Instant.ofEpochSecond(sec, nano).atZone(zone).getHour();
        return hour < DAY_START_HOUR || hour >= DAY_END_HOUR;
    }

    private static void writeEventRefs(DataOutputStream out, PacketRef[] refs) throws IOException {
        out.writeInt(refs.length);
        for (PacketRef r : refs) {
            out.writeLong(r.payloadOffset);
            out.writeInt(r.payloadSize);
            out.writeLong(r.unixStart);
            out.writeLong(r.unixEnd);
            // Low 32 bits. Read back unsigned. A DV packet vector cannot exceed 2^31-1 elements.
            out.writeInt((int) r.numElements);
            out.writeLong(r.firstEventIndex);
            out.writeLong(r.wrapOffset);
            out.writeInt(r.streamId);
        }
    }

    private static PacketRef[] readRefs(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > INDEX_CACHE_MAX_PACKETS) {
            throw new IOException("bad packet ref count " + n);
        }
        PacketRef[] refs = new PacketRef[n];
        for (int i = 0; i < n; i++) {
            refs[i] = new PacketRef(in.readLong(), in.readInt(), in.readLong(), in.readLong(),
                    in.readInt() & 0xffffffffL, 0, in.readLong());
        }
        return refs;
    }

    private static void writeRefs(DataOutputStream out, PacketRef[] refs) throws IOException {
        out.writeInt(refs.length);
        for (PacketRef r : refs) {
            out.writeLong(r.payloadOffset);
            out.writeInt(r.payloadSize);
            out.writeLong(r.unixStart);
            out.writeLong(r.unixEnd);
            out.writeInt((int) r.numElements);
            out.writeLong(r.wrapOffset);
        }
    }

    @Override
    public synchronized AEPacketRaw readPacketByNumber(int n) throws IOException {
        ensureChannelOpen();
        if (n == 0) {
            n = 1;
        }
        boolean forwards = n > 0;
        ensureReadableOrThrow(forwards);
        // Two EVTS streams share one index that is not time order. Count slices
        // must follow the same unix playhead as CountDuration, or IN/OUT replay
        // loops a short file-order burst instead of the marked interval.
        if (flyEyeNativePair || multiDevicePlayback) {
            return readFlyEyeNativePairByCount(n);
        }
        flyEyeCdPlayheadSet = false;
        long limitOut = forwardReadLimit();
        long limitIn = 0;
        long pos0 = position;
        if (forwards) {
            long start = position;
            int cappedN = Math.min(n, MAX_EVENTS_PER_READ);
            if (!hasPolarity()) {
                cappedN = Math.min(cappedN, 1);
            }
            long end = Math.min(limitOut, position + cappedN);
            if (start >= end) {
                throw new EOFException();
            }
            position = end;
            long tStart = timestampAtLong(start);
            currentStartTimestamp = (int) tStart;
            long tEnd = timestampAtLong(Math.max(start, end - 1));
            collectTypedForWindow(tStart, tEnd, start, end);
            firePosition();
            AEPacketRaw pkt = extractPolarity(start, end);
            notePositionAfterRead();
            logPlaybackRead("readPacketByNumber n=%d pos %d->%d [%d,%d) events=%d",
                    n, pos0, position, start, end, pkt.getNumEvents());
            return pkt;
        }
        // Backwards: events in [start, position), then move position to start.
        int cappedN = Math.min(-n, MAX_EVENTS_PER_READ);
        if (!hasPolarity()) {
            cappedN = Math.min(cappedN, 1);
        }
        long end = position;
        long start = Math.max(limitIn, end - cappedN);
        if (start >= end) {
            throw new EOFException("reached start of file");
        }
        position = start;
        notePositionAfterRead();
        long t0 = timestampAtLong(start);
        long t1 = timestampAtLong(Math.max(start, end - 1));
        currentStartTimestamp = (int) t0;
        collectTypedForWindow(t0, t1, start, end);
        firePosition();
        AEPacketRaw pkt = extractPolarity(start, end);
        logPlaybackRead("readPacketByNumber n=%d (back) pos %d->%d [%d,%d) events=%d",
                n, pos0, position, start, end, pkt.getNumEvents());
        return pkt;
    }

    @Override
    public synchronized AEPacketRaw readPacketByTime(int dt) throws IOException {
        ensureChannelOpen();
        throwIfReadAbandoned();
        if (dt == 0) {
            dt = 1;
        }
        boolean forwards = dt > 0;
        ensureReadableOrThrow(forwards);
        long limitOut = forwardReadLimit();
        long limitIn = 0;
        long pos0 = position;
        // Approx timestamps from packet table only — do not decompress here (slider/UI race).
        long tRead = System.nanoTime();
        lastPolarityEventSkip = effectivePolarityEventSkip();
        if (!hasPolarity()) {
            return readTypedSliceByTime(dt, pos0, tRead);
        }
        if (flyEyeNativePair || multiDevicePlayback) {
            return readFlyEyeNativePairByTime(dt, pos0, tRead, limitOut);
        }
        if (forwards) {
            long start = position;
            long tStart = timestampApproxLong(start);
            long target = tStart + dt;
            long end;
            long tFind = System.nanoTime();
            end = findEndIndexByTime(start, target, limitOut);
            profNsFindEnd += System.nanoTime() - tFind;
            long maxSource = maxSourceEventsPerRead();
            boolean capped = end - start > maxSource;
            if (capped) {
                end = start + maxSource;
                profCappedSlices++;
            }
            if (start >= end) {
                throw new EOFException();
            }
            position = end;
            boolean exactWindow = eventRangeNeedsTimesliceScan(start, end);
            long t0 = exactWindow ? timestampAtLong(start) : timestampApproxLong(start);
            currentStartTimestamp = (int) t0;
            long tEnd = exactWindow
                    ? timestampAtLong(Math.max(start, end - 1))
                    : timestampApproxLong(Math.max(start, end - 1));
            long tCol = System.nanoTime();
            collectTypedForWindow(t0, tEnd, start, end);
            profNsCollect += System.nanoTime() - tCol;
            firePosition();
            AEPacketRaw pkt = extractPolarity(start, end);
            profSlices++;
            profEvents += pkt.getNumEvents();
            profNsRead += System.nanoTime() - tRead;
            logPlaybackRead("readPacketByTime dt=%d pos %d->%d source=%d packed=%d evSkip=%d maxSource=%d t=%d..%d%s",
                    dt, pos0, position, end - start, pkt.getNumEvents(), lastPolarityEventSkip,
                    maxSource, t0, tEnd, capped ? " capped" : "");
            notePositionAfterRead();
            return pkt;
        }
        // Backwards: exclusive end is current position; find start with ts >= target.
        long end = position;
        if (end <= limitIn) {
            throw new EOFException("reached start of file");
        }
        long tEnd = timestampApproxLong(Math.max(limitIn, end - 1));
        long target = tEnd + dt; // dt < 0
        long start = findStartIndexByTime(end, target, limitIn);
        long maxSource = maxSourceEventsPerRead();
        boolean capped = end - start > maxSource;
        if (capped) {
            start = end - maxSource;
        }
        if (start >= end) {
            throw new EOFException("reached start of file");
        }
        position = start;
        boolean exactWindow = eventRangeNeedsTimesliceScan(start, end);
        long t0 = exactWindow ? timestampAtLong(start) : timestampApproxLong(start);
        currentStartTimestamp = (int) t0;
        long t1 = exactWindow
                ? timestampAtLong(Math.max(start, end - 1))
                : timestampApproxLong(Math.max(start, end - 1));
        collectTypedForWindow(t0, t1, start, end);
        firePosition();
        AEPacketRaw pkt = extractPolarity(start, end);
        notePositionAfterRead();
        logPlaybackRead("readPacketByTime dt=%d (back) pos %d->%d source=%d packed=%d evSkip=%d maxSource=%d t=%d..%d%s",
                dt, pos0, position, end - start, pkt.getNumEvents(), lastPolarityEventSkip,
                maxSource, t0, t1, capped ? " capped" : "");
        return pkt;
    }

    /**
     * CountDuration for frame/IMU-only files: advance a time playhead by {@code dt}
     * µs and hold the last frame at that time. Do not step one timeline mark per
     * ViewLoop frame (that played at render FPS whenever dt was less than the
     * inter-frame gap).
     */
    private AEPacketRaw readTypedSliceByTime(int dt, long pos0, long tRead) throws IOException {
        if (!typedPlayheadSet) {
            syncTypedPlayheadFromPosition();
        }
        boolean forwards = dt > 0;
        long tFirst = typedFirstTs();
        long tLast = typedLimitTs();
        if (forwards) {
            if (typedPlayheadUs >= tLast) {
                throw new EOFException();
            }
            long t0 = typedPlayheadUs;
            long t1 = t0 + dt;
            if (t1 > tLast) {
                t1 = tLast;
            }
            collectTypedForWindow(t0, t1, -1, -1);
            typedPlayheadUs = t1;
            currentStartTimestamp = (int) t0;
            applyTypedPlayheadToPosition(t1);
            firePosition();
            notePositionAfterRead();
            AEPacketRaw pkt = new AEPacketRaw(0);
            profSlices++;
            profNsRead += System.nanoTime() - tRead;
            logPlaybackRead("readTypedSliceByTime dt=%d pos %d->%d t=%d..%d frames=%d",
                    dt, pos0, position, t0, t1, pendingFrames.size());
            return pkt;
        }
        if (typedPlayheadUs <= tFirst) {
            throw new EOFException("reached start of file");
        }
        long t1 = typedPlayheadUs;
        long t0 = t1 + dt;
        if (t0 < tFirst) {
            t0 = tFirst;
        }
        collectTypedForWindow(t0, t1, -1, -1);
        typedPlayheadUs = t0;
        currentStartTimestamp = (int) t0;
        applyTypedPlayheadToPosition(t0);
        firePosition();
        notePositionAfterRead();
        logPlaybackRead("readTypedSliceByTime dt=%d (back) pos %d->%d t=%d..%d frames=%d",
                dt, pos0, position, t0, t1, pendingFrames.size());
        return new AEPacketRaw(0);
    }

    private long typedFirstTs() {
        return timelineTimestamps.length == 0 ? 0 : (timelineTimestamps[0] & 0xffffffffL);
    }

    private long typedLastTs() {
        return timelineTimestamps.length == 0 ? 0
                : (timelineTimestamps[timelineTimestamps.length - 1] & 0xffffffffL);
    }

    /** Last playable time: file end, or IN/OUT mark when armed. */
    private long typedLimitTs() {
        long last = typedLastTs();
        if (outLoopArmed && isMarkOutSet()) {
            long outIdx = Math.max(0, effectiveMarkOut() - 1);
            last = Math.min(last, timestampApproxLong(outIdx));
        }
        return last;
    }

    private long timelineOriginUs() {
        if (hasPolarity() && eventRefs.length > 0) {
            return eventRefs[0].unixStart;
        }
        return typedFirstTs();
    }

    private void syncTypedPlayheadFromPosition() {
        if (hasPolarity() || timelineTimestamps.length == 0) {
            typedPlayheadSet = false;
            return;
        }
        typedPlayheadUs = timestampApproxLong(Math.min(Math.max(0, position), playableSize() - 1));
        typedPlayheadSet = true;
        currentStartTimestamp = (int) typedPlayheadUs;
    }

    private void applyTypedPlayheadToPosition(long t) {
        long n = playableSize();
        if (n <= 0) {
            position = 0;
            return;
        }
        long idx = eventIndexNearestTimestamp(t);
        if (idx < 0) {
            idx = 0;
        } else if (idx > n) {
            idx = n;
        }
        position = idx;
    }

    /**
     * Exclusive end index for events with relative timestamp &lt;= {@code target},
     * at least {@code start + 1}, capped by {@code limit}. Packet-table
     * interpolation unless this window hits inverted/zero-span or mega-span packets.
     */
    private long findEndIndexByTime(long start, long target, long limit) throws IOException {
        if (start >= limit) {
            return start;
        }
        if (findEndWouldHitScanPacket(start, target, limit)) {
            profScanSlices++;
            long dt = target - timestampApproxLong(start);
            return scanEndIndexByActualTime(start, dt, limit);
        }
        long end = start + 1; // at least one event
        int pi = findEventPacket(start);
        while (pi < eventRefs.length && end < limit) {
            PacketRef ref = eventRefs[pi];
            long pktEnd = Math.min(limit, ref.firstEventIndex + ref.numElements);
            if (pktEnd <= start) {
                pi++;
                continue;
            }
            if (ref.unixEnd <= target) {
                end = pktEnd;
                pi++;
                continue;
            }
            if (ref.unixEnd <= ref.unixStart || ref.numElements <= 0) {
                return Math.min(limit, Math.max(end, start + 1));
            }
            double frac = (target - (double) ref.unixStart) / (double) (ref.unixEnd - ref.unixStart);
            if (frac < 0) {
                frac = 0;
            } else if (frac > 1) {
                frac = 1;
            }
            long estExclusive = ref.firstEventIndex + 1
                    + (long) Math.round(frac * Math.max(0, ref.numElements - 1));
            return Math.max(start + 1, Math.min(pktEnd, estExclusive));
        }
        return Math.min(limit, end);
    }

    /** True if packet-table walk from {@code start} to {@code target} visits a scan packet. */
    private boolean findEndWouldHitScanPacket(long start, long target, long limit) {
        if (!scanTimesliceInPacket || eventRefs.length == 0) {
            return false;
        }
        int pi = findEventPacket(start);
        while (pi < eventRefs.length) {
            PacketRef ref = eventRefs[pi];
            long pktEnd = Math.min(limit, ref.firstEventIndex + ref.numElements);
            if (pktEnd <= start) {
                pi++;
                continue;
            }
            if (packetNeedsTimesliceScan(ref)) {
                return true;
            }
            if (ref.unixEnd <= target) {
                if (pktEnd >= limit) {
                    return false;
                }
                pi++;
                continue;
            }
            return false;
        }
        return false;
    }

    /** Stop a timeslice when file order jumps to another camera's clock. */
    private static long timesliceClockSplitUs(long dtAbs) {
        return Math.max(Math.max(1L, dtAbs), INDEPENDENT_CLOCK_SPLIT_US);
    }

    /**
     * Walk actual event timestamps from {@code start} until {@code origin+dt}.
     * Uses the first event's own clock so packet-table Unix vs FlatBuffer Unix
     * mismatches cannot collapse the slice to one event. A large backward jump
     * (independent FlyEye clocks concatenated in one EVTS packet) ends the
     * slice instead of packing the other camera until {@link #MAX_EVENTS_PER_READ}.
     */
    private long scanEndIndexByActualTime(long start, long dt, long limit) throws IOException {
        long goalDelta = Math.max(1L, dt);
        long split = timesliceClockSplitUs(goalDelta);
        long i = start;
        long origin = Long.MIN_VALUE;
        long wrap = 0;
        long lastTs = Long.MIN_VALUE;
        int pi = -1;
        Aedat4PolaritySamples packet = null;
        int nEl = 0;
        PacketRef ref = null;
        while (i < limit) {
            if ((i & 1023L) == 0L) {
                throwIfReadAbandoned();
            }
            int p = findEventPacket(i);
            if (p != pi) {
                throwIfReadAbandoned();
                pi = p;
                ref = eventRefs[pi];
                packet = polarityAt(pi);
                nEl = packet.length();
                wrap = ref.wrapOffset;
                lastTs = Long.MIN_VALUE;
            }
            int local = saturateToInt(i - ref.firstEventIndex);
            if (local < 0 || local >= nEl || !packet.load(local)) {
                i = ref.firstEventIndex + Math.max(1, ref.numElements);
                continue;
            }
            long ts = packet.timestamp - baseUnixUs + wrap;
            if (lastTs != Long.MIN_VALUE && ts < lastTs
                    && lastTs - ts > TimestampUnwrapper.WRAP_DETECT_US) {
                wrap += TimestampUnwrapper.UINT32_US;
                ts += TimestampUnwrapper.UINT32_US;
            }
            lastTs = ts;
            if (origin == Long.MIN_VALUE) {
                origin = ts;
            } else if (ts - origin > goalDelta) {
                return Math.max(start + 1, i);
            } else if (origin - ts > split) {
                logTimesliceClockSplit(false, origin, ts, start, i);
                return Math.max(start + 1, i);
            }
            i++;
        }
        return Math.max(start + 1, Math.min(limit, i));
    }

    private void logTimesliceClockSplit(boolean backward, long origin, long ts, long start, long i) {
        if (!shouldLogPlaybackFine()) {
            return;
        }
        log.fine(String.format(
                "AEDAT-4 timeslice scan stopped on clock split (%s): origin=%d ts=%d dt=%dus index %d->%d",
                backward ? "back" : "fwd", origin, ts, origin - ts, start, i));
    }

    /**
     * Inclusive start index for a backward window ending at exclusive {@code end},
     * covering events with approx timestamp &gt;= {@code target}, floored by {@code limitIn}.
     * At least one event when {@code end > limitIn}.
     */
    private long findStartIndexByTime(long end, long target, long limitIn) throws IOException {
        if (end <= limitIn) {
            return limitIn;
        }
        if (findStartWouldHitScanPacket(end, target, limitIn)) {
            long dt = target - timestampApproxLong(Math.max(limitIn, end - 1));
            return scanStartIndexByActualTime(end, dt, limitIn);
        }
        long start = end - 1; // at least one event
        int pi = findEventPacket(end - 1);
        while (pi >= 0 && start > limitIn) {
            PacketRef ref = eventRefs[pi];
            long pktStart = ref.firstEventIndex;
            long pktEnd = pktStart + ref.numElements;
            long segStart = Math.max(limitIn, pktStart);
            long segEnd = Math.min(end, pktEnd);
            if (segStart >= segEnd) {
                pi--;
                continue;
            }
            if (ref.unixEnd < target) {
                return start;
            }
            if (ref.unixStart >= target) {
                start = segStart;
                pi--;
                continue;
            }
            if (ref.unixEnd <= ref.unixStart || ref.numElements <= 0) {
                return Math.max(limitIn, Math.min(start, segStart));
            }
            double frac = (target - (double) ref.unixStart) / (double) (ref.unixEnd - ref.unixStart);
            if (frac < 0) {
                frac = 0;
            } else if (frac > 1) {
                frac = 1;
            }
            long estInclusive = ref.firstEventIndex
                    + (long) Math.round(frac * Math.max(0, ref.numElements - 1));
            return Math.max(segStart, Math.min(segEnd - 1, estInclusive));
        }
        return Math.max(limitIn, start);
    }

    /** True if backward packet-table walk from {@code end} to {@code target} visits a scan packet. */
    private boolean findStartWouldHitScanPacket(long end, long target, long limitIn) {
        if (!scanTimesliceInPacket || eventRefs.length == 0 || end <= limitIn) {
            return false;
        }
        int pi = findEventPacket(end - 1);
        while (pi >= 0) {
            PacketRef ref = eventRefs[pi];
            long pktStart = ref.firstEventIndex;
            long pktEnd = pktStart + ref.numElements;
            long segStart = Math.max(limitIn, pktStart);
            long segEnd = Math.min(end, pktEnd);
            if (segStart >= segEnd) {
                pi--;
                continue;
            }
            if (packetNeedsTimesliceScan(ref)) {
                return true;
            }
            if (ref.unixEnd < target) {
                return false;
            }
            if (ref.unixStart >= target) {
                if (segStart <= limitIn) {
                    return false;
                }
                pi--;
                continue;
            }
            return false;
        }
        return false;
    }

    /**
     * Walk actual event timestamps backward from exclusive {@code end} until
     * {@code origin+dt} ({@code dt} is negative). Origin is the last event
     * before {@code end}.
     */
    private long scanStartIndexByActualTime(long end, long dt, long limitIn) throws IOException {
        long i = end - 1;
        if (i < limitIn) {
            return limitIn;
        }
        long origin = Long.MIN_VALUE;
        long wrap = 0;
        long lastTs = Long.MIN_VALUE;
        int pi = -1;
        Aedat4PolaritySamples packet = null;
        int nEl = 0;
        PacketRef ref = null;
        while (i >= limitIn) {
            if ((i & 1023L) == 0L) {
                throwIfReadAbandoned();
            }
            int p = findEventPacket(i);
            if (p != pi) {
                throwIfReadAbandoned();
                pi = p;
                ref = eventRefs[pi];
                packet = polarityAt(pi);
                nEl = packet.length();
                wrap = ref.wrapOffset;
                lastTs = Long.MIN_VALUE;
            }
            int local = saturateToInt(i - ref.firstEventIndex);
            if (local < 0 || local >= nEl || !packet.load(local)) {
                i = ref.firstEventIndex - 1;
                continue;
            }
            long ts = packet.timestamp - baseUnixUs + wrap;
            if (lastTs != Long.MIN_VALUE && ts > lastTs
                    && ts - lastTs > TimestampUnwrapper.WRAP_DETECT_US) {
                wrap -= TimestampUnwrapper.UINT32_US;
                ts -= TimestampUnwrapper.UINT32_US;
            }
            lastTs = ts;
            if (origin == Long.MIN_VALUE) {
                origin = ts;
            } else {
                long goalDelta = Math.max(1L, -dt);
                long split = timesliceClockSplitUs(goalDelta);
                if (origin - ts > goalDelta) {
                    return Math.max(limitIn, Math.min(end - 1, i + 1));
                }
                if (ts - origin > split) {
                    logTimesliceClockSplit(true, origin, ts, i + 1, end);
                    return Math.max(limitIn, Math.min(end - 1, i + 1));
                }
            }
            i--;
        }
        return Math.max(limitIn, i + 1);
    }

    private void ensureReadableOrThrow(boolean forwards) throws EOFException {
        if (liveTail && forwards) {
            long waitUntil = System.nanoTime() + 30_000_000L;
            while (playableSize() == 0 || (position >= playableSize() && !isMarkOutSet())) {
                refreshLiveCatalog();
                if (playableSize() > 0 && (position < playableSize() || isMarkOutSet())) {
                    break;
                }
                if (System.nanoTime() >= waitUntil) {
                    throw new EOFException("live edge");
                }
                try {
                    Thread.sleep(5);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new EOFException("live edge");
                }
            }
        }
        if (playableSize() == 0) {
            throw new EOFException("AEDAT-4 file has no playable timeline (no events/frames/IMU)");
        }
        if (forwards) {
            if (!atOutMarkerOrFileEnd()) {
                return;
            }
            if (repeat) {
                try {
                    rewind();
                } catch (IOException e) {
                    throw new EOFException(e.toString());
                }
                if (atOutMarkerOrFileEnd()) {
                    throw new EOFException();
                }
                return;
            }
            throw new EOFException();
        }
        if (position > 0) {
            return;
        }
        if (flyEyeNativePair && flyEyeCdPlayheadSet && flyEyeCdPlayheadUs > flyEyeUnixMin) {
            return;
        }
        if (!hasPolarity() && typedPlayheadSet && typedPlayheadUs > typedFirstTs()) {
            return;
        }
        throw new EOFException("reached start of file");
    }

    /**
     * Exclusive end of the next forward packet. IN/OUT only bound playback while
     * {@link #outLoopArmed} and the cursor is still before OUT. A seek to or past
     * OUT plays through to the file end so the slider can place new markers.
     */
    private long forwardReadLimit() {
        long out = effectiveMarkOut();
        if (outLoopArmed && position < out) {
            return out;
        }
        return playableSize();
    }

    /**
     * True when the next forward read should rewind (if repeat) or EOF: end of
     * file, or OUT reached by playback (not by slider seek).
     */
    private boolean atOutMarkerOrFileEnd() {
        if (flyEyeNativePair && flyEyeCdPlayheadSet) {
            long tLast = flyEyeUnixMax;
            if (outLoopArmed && isMarkOutSet()) {
                long outIdx = Math.max(0, effectiveMarkOut() - 1);
                tLast = Math.min(tLast, timestampApproxLong(outIdx));
            }
            return flyEyeCdPlayheadUs > tLast;
        }
        if (!hasPolarity() && typedPlayheadSet && typedPlayheadUs >= typedLimitTs()) {
            return true;
        }
        if (position >= playableSize()) {
            return true;
        }
        return outLoopArmed && isMarkOutSet() && position >= effectiveMarkOut();
    }

    /** Re-arm OUT looping once the cursor is again before OUT (e.g. reverse). */
    private void notePositionAfterRead() {
        if (position < effectiveMarkOut()) {
            outLoopArmed = true;
        }
    }

    private long effectiveMarkOut() {
        return Math.min(markOut, playableSize());
    }

    private boolean shouldLogPlaybackFine() {
        if (!log.isLoggable(Level.FINE)) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastPlaybackFineLogMs < PLAYBACK_FINE_INTERVAL_MS) {
            return false;
        }
        lastPlaybackFineLogMs = now;
        return true;
    }

    private void logPlaybackRead(String fmt, Object... args) {
        if (shouldLogPlaybackFine()) {
            log.fine(String.format(fmt, args));
        }
    }

    private void firePosition() {
        support.firePropertyChange(AEInputStream.EVENT_POSITION, null, position);
    }

    @Override
    public boolean isNonMonotonicTimeExceptionsChecked() { return nonMonotonicTimeExceptionsChecked; }

    @Override
    public void setNonMonotonicTimeExceptionsChecked(boolean yes) { nonMonotonicTimeExceptionsChecked = yes; }

    @Override
    public long getAbsoluteStartingTimeMs() { return baseUnixUs / 1000L; }

    /** File epoch in Unix microseconds (AEDAT-4 packet timestamps). */
    public long getBaseUnixUs() {
        return baseUnixUs;
    }

    @Override
    public ZoneId getZoneId() { return zoneId != null ? zoneId : ZoneId.systemDefault(); }

    @Override
    public int getDurationUs() {
        long d = getDurationUsLong();
        if (d > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (d < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) d;
    }

    /** Unwrapped duration in µs. Longer than ~35.8 min (2^31 µs) does not fit in {@link #getDurationUs()}. */
    @Override
    public long getDurationUsLong() {
        if (durationUsCache != Long.MIN_VALUE) {
            return durationUsCache;
        }
        durationUsCache = computeDurationUsLong();
        return durationUsCache;
    }

    private long computeDurationUsLong() {
        if (flyEyeNativePair && eventRefs.length > 0) {
            return Math.max(0L, flyEyeUnixMax - flyEyeUnixMin);
        }
        if (hasPolarity() && eventRefs.length > 0) {
            long origin = eventRefs[0].unixStart;
            long last = eventRefs[eventRefs.length - 1].unixEnd;
            if (last >= origin) {
                return last - origin;
            }
            long[] ends = new long[eventRefs.length];
            for (int i = 0; i < eventRefs.length; i++) {
                ends[i] = eventRefs[i].unixEnd;
            }
            return polarityTimelineSpanUs(origin, ends);
        }
        if (timelineTimestamps.length == 0) {
            return 0;
        }
        return (timelineTimestamps[timelineTimestamps.length - 1] & 0xffffffffL)
                - (timelineTimestamps[0] & 0xffffffffL);
    }

    /**
     * Span from {@code origin} to the last packet end. When that end is before
     * the origin (trailing rows merged from a cassette that had no FileDataTable),
     * use the latest end that is still at or after the origin.
     */
    static long polarityTimelineSpanUs(long origin, long[] unixEnd) {
        if (unixEnd == null || unixEnd.length == 0) {
            return 0;
        }
        long end = unixEnd[unixEnd.length - 1];
        if (end < origin) {
            end = origin;
            int before = 0;
            for (long e : unixEnd) {
                if (e > end) {
                    end = e;
                }
                if (e < origin) {
                    before++;
                }
            }
            if (before > 0) {
                log.info(String.format(
                        "AEDAT-4 packet table: %d polarity packets end before the recording start"
                                + " (a cassette merged while still open has no FileDataTable and those rows stay at time 0)."
                                + " Duration %s is taken from the later packets.",
                        before, AEViewer.formatRecordingDurationUs(Math.max(0L, end - origin))));
            }
        }
        return Math.max(0L, end - origin);
    }

    @Override
    public int getFirstTimestamp() {
        if (hasPolarity()) {
            return eventRefs.length == 0 ? 0 : (int) eventRefs[0].unixStart;
        }
        return timelineTimestamps.length == 0 ? 0 : timelineTimestamps[0];
    }

    @Override
    public PropertyChangeSupport getSupport() { return support; }

    @Override
    public void addPropertyChangeListener(PropertyChangeListener listener) { support.addPropertyChangeListener(listener); }

    @Override
    public void removePropertyChangeListener(PropertyChangeListener listener) { support.removePropertyChangeListener(listener); }

    @Override
    public File getFile() { return file; }

    @Override
    public int getLastTimestamp() {
        if (hasPolarity()) {
            return eventRefs.length == 0 ? 0 : (int) eventRefs[eventRefs.length - 1].unixEnd;
        }
        return timelineTimestamps.length == 0 ? 0 : timelineTimestamps[timelineTimestamps.length - 1];
    }

    @Override
    public int getMostRecentTimestamp() {
        if (!hasPolarity() && typedPlayheadSet) {
            return (int) typedPlayheadUs;
        }
        if (playableSize() == 0) {
            return 0;
        }
        long index = Math.max(0, Math.min(position - 1, playableSize() - 1));
        return timestampApprox(index);
    }

    @Override
    public void setFile(File file) { this.file = file; }

    @Override
    public int getTimestampResetBitmask() { return timestampResetBitmask; }

    @Override
    public void setTimestampResetBitmask(int timestampResetBitmask) { this.timestampResetBitmask = timestampResetBitmask; }

    @Override
    public void close() throws IOException {
        try {
            persistMarks();
        } catch (Exception e) {
            log.warning("Could not persist AEDAT-4 marks: " + e);
        }
        clearEventPacketCache();
        if (channel != null) {
            channel.close();
        }
        if (randomAccessFile != null) {
            randomAccessFile.close();
        }
    }

    /**
     * Restores IN/OUT/other marks from the shared tmpdir CSV cache (same files
     * as AEDAT-2 {@link AEFileInputStream}). Positions are event indices for
     * AEDAT-4. Applies marks to the player slider when available.
     */
    @Override
    public void marksInitialize() {
        Marks saved = AEFileInputStream.marksGetForFile(file, eventStreamId);
        if (saved == null) {
            saved = claimLegacySharedMarks();
        }
        if (saved == null) {
            clearMarks();
            return;
        }
        long n = playableSize();
        if (n <= 0) {
            clearMarks();
            return;
        }
        markIn = clampMark(saved.markIn, 0, n);
        long out = saved.markOut;
        // MAX, negative, or this stream's event count means OUT was never set.
        boolean explicitOut = out != Long.MAX_VALUE && out >= 0 && out < n;
        if (!explicitOut) {
            out = n;
        }
        markOut = clampMark(out, markIn, n);
        if (markOut >= n) {
            markOut = n;
            explicitOut = false;
        }
        liveMarkOutFollowsEnd = !explicitOut;
        markers.clear();
        flightMarkers.clear();
        if (saved.otherMarks != null) {
            for (Long m : saved.otherMarks) {
                if (m != null && m >= 0 && m < n) {
                    markers.add(m);
                }
            }
        }
        if (saved.flightMarks != null) {
            for (Long m : saved.flightMarks) {
                if (m != null && markers.contains(m)) {
                    flightMarkers.add(m);
                }
            }
        }
        position = markIn;
        outLoopArmed = true;
        final Marks applied = snapshotMarks();
        support.firePropertyChange(AEInputStream.EVENT_MARKS_LOADED, null, applied);
        // Do not call setMarks here: AEPlayer has not assigned aeInputStream yet.
        // AEPlayer.done() applies marks on the EDT after the stream is live.
        log.info(String.format("Restored AEDAT-4 marks for %s stream %d: %s",
                file.getName(), eventStreamId, applied));
    }

    /**
     * Older builds stored every camera in one sidecar, and stored an unset OUT
     * as that camera's event count. Keep the sidecar only for the camera whose
     * length matches, and drop it so the other camera does not reopen it as OUT.
     */
    private Marks claimLegacySharedMarks() {
        Marks legacy = AEFileInputStream.marksGetForFile(file);
        long n = playableSize();
        if (!AEFileInputStream.marksBelongToStream(legacy, n)) {
            if (legacy != null && file != null) {
                log.info("Ignoring shared marks for AEDAT-4 stream " + eventStreamId
                        + " of " + file.getName()
                        + " (saved from another camera, markOut=" + legacy.markOut + ")");
            }
            return null;
        }
        Marks copy = new Marks();
        copy.markIn = legacy.markIn;
        copy.markOut = Long.MAX_VALUE;
        if (legacy.otherMarks != null) {
            copy.otherMarks.addAll(legacy.otherMarks);
        }
        AEFileInputStream.marksPutForFile(file, eventStreamId, copy);
        File dest = AEFileInputStream.marksCacheFile(file, eventStreamId);
        if (!dest.isFile()) {
            log.warning("Could not store per-stream marks; leaving the shared sidecar");
            return copy;
        }
        AEFileInputStream.marksPutForFile(file, null);
        log.info("Moved shared marks onto AEDAT-4 stream " + eventStreamId + " for " + file.getName());
        return copy;
    }

    /** Current IN/OUT/other marks (for player UI after open). */
    public Marks getPlaybackMarks() {
        return snapshotMarks();
    }

    /**
     * Apply marks without moving the playhead. Used when a live recording
     * already has IN/OUT/markers and the reader is opened for timeshift.
     */
    public void installPlaybackMarks(Marks saved) {
        if (saved == null) {
            clearMarks();
            return;
        }
        long n = playableSize();
        markIn = saved.markIn < 0 ? 0 : saved.markIn;
        if (n > 0 && markIn > n) {
            markIn = n;
        }
        boolean follow = saved.markOut == Long.MAX_VALUE || saved.markOut < 0;
        if (follow) {
            liveMarkOutFollowsEnd = true;
            markOut = n;
        } else {
            liveMarkOutFollowsEnd = false;
            markOut = saved.markOut;
            if (n > 0 && markOut > n) {
                markOut = n;
            }
        }
        markers.clear();
        flightMarkers.clear();
        if (saved.otherMarks != null) {
            for (Long m : saved.otherMarks) {
                if (m != null && m >= 0 && (n <= 0 || m <= n)) {
                    markers.add(m);
                }
            }
        }
        if (saved.flightMarks != null) {
            for (Long m : saved.flightMarks) {
                if (m != null && markers.contains(m)) {
                    flightMarkers.add(m);
                }
            }
        }
        support.firePropertyChange(AEInputStream.EVENT_MARKS_LOADED, null, snapshotMarks());
    }

    /** Writes current marks into the shared tmpdir CSV cache (or deletes the sidecar). */
    private void persistMarks() {
        if (file == null) {
            return;
        }
        if (isMarkInSet() || isMarkOutSet() || !markers.isEmpty()) {
            AEFileInputStream.marksPutForFile(file, eventStreamId, snapshotMarks());
            log.fine("Persisted AEDAT-4 marks for stream " + eventStreamId + " of " + file.getAbsolutePath());
        } else {
            AEFileInputStream.marksPutForFile(file, eventStreamId, null);
        }
    }

    private Marks snapshotMarks() {
        Marks m = new Marks();
        m.markIn = markIn;
        // Unset OUT is a sentinel, not this stream's event count. The count of
        // the shorter camera was reloaded as a real OUT on the longer one.
        boolean unsetOut = liveMarkOutFollowsEnd || markOut < 0 || markOut >= playableSize();
        m.markOut = unsetOut ? Long.MAX_VALUE : markOut;
        m.otherMarks.addAll(markers);
        m.flightMarks.addAll(flightMarkers);
        return m;
    }

    private static long clampMark(long v, long min, long max) {
        if (v < min) {
            return min;
        }
        if (v > max) {
            return max;
        }
        return v;
    }

    @Override
    public int getCurrentStartTimestamp() { return currentStartTimestamp; }

    @Override
    public void setCurrentStartTimestamp(int currentStartTimestamp) {
        this.currentStartTimestamp = currentStartTimestamp;
        if (!hasPolarity()) {
            typedPlayheadUs = currentStartTimestamp & 0xffffffffL;
            typedPlayheadSet = true;
        }
    }

    /**
     * Packet-table binary search to the event index nearest {@code timestampUs}
     * (relative µs). Does not decompress packets.
     */
    @Override
    public synchronized void setPositionFromTimestamp(int timestampUs) {
        abandonCurrentRead = false;
        long t = timestampUs & 0xffffffffL;
        if (hasPolarity() && eventRefs.length > 0 && t > eventRefs[eventRefs.length - 1].unixEnd) {
            position(playableSize());
            return;
        }
        if (!hasPolarity() && timelineTimestamps.length > 0
                && t > (timelineTimestamps[timelineTimestamps.length - 1] & 0xffffffffL)) {
            position(playableSize());
            typedPlayheadUs = t;
            typedPlayheadSet = true;
            return;
        }
        position(eventIndexNearestTimestamp(t));
    }

    /**
     * Packet-table seek using unwrapped relative µs (not truncated to 32-bit).
     */
    public synchronized void setPositionFromTimestampUs(long timestampUs) {
        abandonCurrentRead = false;
        position(eventIndexNearestTimestamp(timestampUs));
    }

    @Override
    public void abandonCurrentRead() {
        abandonCurrentRead = true;
    }

    /** Long extract should return so a seek can take this stream's lock. */
    private void throwIfReadAbandoned() throws PlaybackSeekAbandoned {
        if (abandonCurrentRead) {
            throw new PlaybackSeekAbandoned();
        }
    }

    /**
     * Nearest playable event index for relative timestamp {@code t} using only
     * the sparse packet table (or timeline). No file I/O.
     */
    long eventIndexNearestTimestamp(long t) {
        if (!hasPolarity()) {
            int n = timelineTimestamps.length;
            if (n == 0) {
                return 0;
            }
            int lo = 0;
            int hi = n - 1;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if ((timelineTimestamps[mid] & 0xffffffffL) < t) {
                    lo = mid + 1;
                } else {
                    hi = mid;
                }
            }
            if (lo > 0) {
                long a = timelineTimestamps[lo - 1] & 0xffffffffL;
                long b = timelineTimestamps[lo] & 0xffffffffL;
                if (Math.abs(t - a) <= Math.abs(b - t)) {
                    return lo - 1;
                }
            }
            return lo;
        }
        if (eventRefs.length == 0 || eventCount == 0) {
            return 0;
        }
        if (t <= eventRefs[0].unixStart) {
            return eventRefs[0].firstEventIndex;
        }
        PacketRef last = eventRefs[eventRefs.length - 1];
        if (t >= last.unixEnd) {
            return Math.max(0, eventCount - 1);
        }
        int lo = 0;
        int hi = eventRefs.length - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (eventRefs[mid].unixEnd < t) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        PacketRef r = eventRefs[lo];
        if (r.numElements <= 1 || r.unixEnd <= r.unixStart) {
            return r.firstEventIndex;
        }
        double frac = (t - r.unixStart) / (double) (r.unixEnd - r.unixStart);
        if (frac < 0) {
            frac = 0;
        } else if (frac > 1) {
            frac = 1;
        }
        long idx = r.firstEventIndex + Math.round(frac * (r.numElements - 1));
        return Math.max(0, Math.min(eventCount - 1, idx));
    }

    @Override
    public boolean toggleMarker() {
        return toggleMarkerAt(position);
    }

    @Override
    public boolean toggleMarkerAt(long eventPos) {
        Long here = eventPos;
        boolean added = markers.add(here);
        if (!added) {
            markers.remove(here);
            flightMarkers.remove(here);
        }
        fireMarkToggledOnEdt(added ? null : here, added ? here : null);
        return added;
    }

    @Override
    public long addFlightMarkerAtTimestampUs(long timestampUs) {
        return addFlightMarkerAtTimestampUs(timestampUs, 0L);
    }

    @Override
    public long addFlightMarkerAtTimestampUs(long timestampUs, long nearbyWindowUs) {
        final Long here;
        synchronized (this) {
            here = indexForPlaybackTime(timestampUs);
            if (hasMarkerNearTime(timestampUs, nearbyWindowUs) || !markers.add(here)) {
                return -1L;
            }
            flightMarkers.add(here);
        }
        fireMarkToggledOnEdt(null, here);
        return here;
    }

    /** Event index for a playback-slider fraction, without moving the playhead. */
    public long eventIndexForSliderFraction(float frac) {
        double f = frac;
        if (f < 0d) {
            f = 0d;
        } else if (f > 1d) {
            f = 1d;
        }
        if (!usesTimeMappedSlider()) {
            return (long) (f * playableSize());
        }
        long dur = getDurationUsLong();
        if (dur <= 0) {
            return (long) (f * playableSize());
        }
        long t = timelineOriginUs() + Math.round(f * dur);
        return indexForPlaybackTime(t);
    }

    public long currentPlaybackTimeUs() {
        if ((flyEyeNativePair || multiDevicePlayback) && flyEyeCdPlayheadSet) {
            return flyEyeCdPlayheadUs;
        }
        if (!hasPolarity() || eventCount <= 0) {
            return 0L;
        }
        long idx = position <= 0 ? 0 : Math.min(position - 1, eventCount - 1);
        return timestampApproxLong(idx);
    }

    /**
     * Event index for an unwrapped playback time. Two-camera indexes are not
     * time-sorted, so the binary search used for one camera would land in the
     * first hour of a long file.
     */
    private long indexForPlaybackTime(long timestampUs) {
        if (flyEyeNativePair || multiDevicePlayback) {
            if (eventCount <= 0) {
                return 0L;
            }
            long idx = eventCountBeforeTime(timestampUs);
            if (idx < 0L) {
                return 0L;
            }
            if (idx >= eventCount) {
                return eventCount - 1;
            }
            return idx;
        }
        return eventIndexNearestTimestamp(timestampUs);
    }

    /** True when some marker already lies within {@code windowUs} of {@code timestampUs}. */
    private boolean hasMarkerNearTime(long timestampUs, long windowUs) {
        if (windowUs <= 0 || markers.isEmpty()) {
            return false;
        }
        if (flyEyeNativePair || multiDevicePlayback) {
            long lo = eventCountBeforeTime(Math.max(0L, timestampUs - windowUs));
            long hi = eventCountBeforeTime(timestampUs + windowUs);
            for (Long mark : markers) {
                if (mark != null && mark >= lo && mark <= hi) {
                    return true;
                }
            }
            return false;
        }
        return hasMarkerWithin(eventIndexNearestTimestamp(timestampUs), windowUs);
    }

    /** True when some marker's packet-table time is within {@code windowUs} of {@code eventIndex}. */
    private boolean hasMarkerWithin(long eventIndex, long windowUs) {
        if (windowUs <= 0) {
            return false;
        }
        long t = timestampApproxLong(eventIndex);
        for (Long mark : markers) {
            long dt = timestampApproxLong(mark) - t;
            if (dt < 0) {
                dt = -dt;
            }
            if (dt <= windowUs) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean removeMarkerAt(long eventPos) {
        Long here = eventPos;
        final boolean removed;
        synchronized (this) {
            removed = markers.remove(here);
            flightMarkers.remove(here);
        }
        if (removed) {
            fireMarkToggledOnEdt(here, null);
        }
        return removed;
    }

    /**
     * Slider labels are Swing. Post the event to the EDT and return. The view
     * loop must not update the slider while it still holds a stream or filter lock,
     * or the EDT stays blocked in the 3D view paint.
     */
    private void fireMarkToggledOnEdt(Long oldValue, Long newValue) {
        Runnable r = () -> support.firePropertyChange(AEInputStream.EVENT_MARK_TOGGLED, oldValue, newValue);
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
        } else {
            SwingUtilities.invokeLater(r);
        }
    }

    @Override
    public synchronized int clearFlightMarkers() {
        int n = 0;
        for (Long pos : new ArrayList<>(flightMarkers)) {
            if (removeMarkerAt(pos)) {
                n++;
            }
        }
        flightMarkers.clear();
        return n;
    }

    @Override
    public int clearJumpMarkers() {
        int n = 0;
        for (Long pos : new ArrayList<>(markers)) {
            if (removeMarkerAt(pos)) {
                n++;
            }
        }
        return n;
    }

    @Override
    public synchronized boolean jumpToNextMarker() {
        lastJumpTimeMs = System.currentTimeMillis();
        Long next = markers.higher(position);
        if (next == null) {
            return false;
        }
        position(next);
        return true;
    }

    /**
     * Jump to the previous marker strictly before {@link #position}.
     * <p>
     * If another marker jump happened within 2&nbsp;s (typically right after
     * {@link #jumpToNextMarker()}), skip that just-reached marker and go to the
     * one before it — otherwise {@code lower(position)} returns the marker we
     * are already on/just past and the jump looks like a no-op.
     */
    @Override
    public synchronized boolean jumpToPrevMarker() {
        Long prev = markers.lower(position);
        if (prev == null) {
            return false;
        }
        if (System.currentTimeMillis() - lastJumpTimeMs <= 2000) {
            Long earlier = markers.lower(prev);
            if (earlier != null) {
                prev = earlier;
            }
        }
        lastJumpTimeMs = System.currentTimeMillis();
        position(prev);
        return true;
    }

    @Override
    public float getFractionalPosition() {
        long n = playableSize();
        return n == 0 ? 0 : (float) position / n;
    }

    /**
     * Fraction of unwrapped recording duration at {@link #position()}.
     */
    public float getFractionalTimePosition() {
        long dur = getDurationUsLong();
        if (dur <= 0) {
            return getFractionalPosition();
        }
        if (!hasPolarity() && typedPlayheadSet) {
            float f = (float) ((typedPlayheadUs - timelineOriginUs()) / (double) dur);
            if (f < 0) {
                return 0;
            }
            if (f > 1) {
                return 1;
            }
            return f;
        }
        if (eventRefs.length == 0) {
            return getFractionalPosition();
        }
        long n = playableSize();
        if (position <= 0) {
            return 0;
        }
        if (n > 0 && position >= n) {
            return 1;
        }
        float f = (float) ((timestampApproxLong(Math.min(position, Math.max(0, n - 1)))
                - timelineOriginUs()) / (double) dur);
        if (f < 0) {
            return 0;
        }
        if (f > 1) {
            return 1;
        }
        return f;
    }

    /**
     * Seek to the packet-table event nearest {@code frac} of recording duration.
     */
    public void setFractionalTimePosition(float frac) {
        frac = Math.max(0, Math.min(1, frac));
        long dur = getDurationUsLong();
        if (dur <= 0) {
            setFractionalPosition(frac);
            return;
        }
        // frac is float; multiplying the long duration in float rounds a 24 h span to ~8 ms steps.
        long t = timelineOriginUs() + (long) ((double) frac * dur);
        position(eventIndexNearestTimestamp(t));
        if (!hasPolarity()) {
            typedPlayheadUs = t;
            typedPlayheadSet = true;
            currentStartTimestamp = (int) t;
        }
    }

    @Override
    public long position() { return position; }

    @Override
    public synchronized void position(long n) {
        long old = position;
        long nEvents = playableSize();
        if (n < 0) {
            n = 0;
        } else if (n > nEvents) {
            n = nEvents;
        }
        position = n;
        outLoopArmed = position < effectiveMarkOut();
        // Packet-table approx only — never decompress on slider seek (that hung ViewLoop).
        long t = playableSize() == 0 ? 0
                : timestampApproxLong(Math.min(Math.max(0, position), playableSize() - 1));
        currentStartTimestamp = (int) t;
        haveEmittedTimestamp = false;
        flyEyeCdPlayheadSet = false;
        if (!hasPolarity()) {
            typedPlayheadUs = t;
            typedPlayheadSet = true;
        }
        // log.fine(String.format("AEDAT-4 position %d->%d approxTs=%d", old, position, t));
        frameCursor = 0;
        imuCursor = 0;
        while (frameCursor < frameRefs.length && frameRefs[frameCursor].unixEnd < t) {
            frameCursor++;
        }
        while (imuCursor < imuRefs.length && imuRefs[imuCursor].unixEnd < t) {
            imuCursor++;
        }
        support.firePropertyChange(AEInputStream.EVENT_REPOSITIONED, old, position);
        // Player slider listens for EVENT_POSITION (not EVENT_REPOSITIONED).
        if (old != position) {
            firePosition();
        }
    }

    @Override
    public void rewind() throws IOException {
        long old = position;
        position = markIn;
        outLoopArmed = true;
        frameCursor = 0;
        imuCursor = 0;
        haveEmittedTimestamp = false;
        flyEyeCdPlayheadSet = false;
        syncTypedPlayheadFromPosition();
        long firstTs = hasPolarity() && eventRefs.length > 0 ? eventRefs[0].unixStart : 0;
        long approx = playableSize() == 0 ? 0
                : timestampApproxLong(Math.min(Math.max(0, position), playableSize() - 1));
        log.fine(String.format(
                "AEDAT-4 rewind pos %d -> %d markIn=%d packetTableFirstTs=%d playheadApprox=%d durationUs=%d events=%d",
                old, position, markIn, firstTs, approx, getDurationUsLong(), playableSize()));
        firePosition();
        support.firePropertyChange(AEInputStream.EVENT_REWOUND, old, position);
    }

    @Override
    public void setFractionalPosition(float frac) {
        double f = Math.max(0d, Math.min(1d, frac));
        // Keep the event count in double. float cannot represent counts above 2^24 exactly.
        position((long) (f * playableSize()));
    }

    @Override
    public long size() { return playableSize(); }

    @Override
    public void clearMarks() {
        long[] oldMarks = new long[]{markIn, markOut};
        markIn = 0;
        liveMarkOutFollowsEnd = true;
        markOut = playableSize();
        outLoopArmed = true;
        markers.clear();
        flightMarkers.clear();
        support.firePropertyChange(AEInputStream.EVENT_MARKS_CLEARED, oldMarks, new long[]{markIn, markOut});
    }

    @Override
    public long setMarkIn() {
        return setMarkInIndex(position);
    }

    private long setMarkInIndex(long idx) {
        if (idx <= markOut) {
            long old = markIn;
            markIn = idx;
            support.firePropertyChange(AEInputStream.EVENT_MARK_IN_SET, old, markIn);
        }
        return markIn;
    }

    @Override
    public synchronized long markInAtTimestampUs(long timestampUs) {
        return setMarkInIndex(eventIndexNearestTimestamp(timestampUs));
    }

    @Override
    public long setMarkOut() {
        return setMarkOutIndex(position);
    }

    private long setMarkOutIndex(long idx) {
        if (idx > markIn) {
            long old = markOut;
            liveMarkOutFollowsEnd = false;
            markOut = idx;
            support.firePropertyChange(AEInputStream.EVENT_MARK_OUT_SET, old, markOut);
        }
        return markOut;
    }

    @Override
    public synchronized long markOutAtTimestampUs(long timestampUs) {
        return setMarkOutIndex(eventIndexNearestTimestamp(timestampUs));
    }

    @Override
    public synchronized boolean toggleMarkerAtTimestampUs(long timestampUs) {
        return toggleMarkerAt(eventIndexNearestTimestamp(timestampUs));
    }

    @Override
    public long timestampUsAt(long eventIndex) {
        if (eventIndex < 0 || playableSize() <= 0) {
            return -1L;
        }
        return timestampApproxLong(eventIndex);
    }

    @Override
    public long getMarkInPosition() { return markIn; }

    @Override
    public long getMarkOutPosition() { return markOut; }

    @Override
    public boolean isMarkInSet() { return markIn != 0; }

    @Override
    public boolean isMarkOutSet() { return markOut != playableSize(); }

    @Override
    public void setRepeat(boolean repeat) { this.repeat = repeat; }

    @Override
    public boolean isRepeat() { return repeat; }

    /**
     * One eye's events inside a playback window. Parallel arrays stay in file
     * order until {@link Aedat4FileInputStream#ensureEyeTimeOrdered}.
     */
    private static final class EyeAccum {
        int[] address = new int[256];
        long[] relTs = new long[256];
        long[] fileUnixUs = new long[256];
        int[] refIndex = new int[256];
        int n;

        void clear() {
            n = 0;
        }

        void add(int addr, long rel, long fileUs, int refIdx) {
            if (n == address.length) {
                int c = address.length * 2;
                address = Arrays.copyOf(address, c);
                relTs = Arrays.copyOf(relTs, c);
                fileUnixUs = Arrays.copyOf(fileUnixUs, c);
                refIndex = Arrays.copyOf(refIndex, c);
            }
            address[n] = addr;
            relTs[n] = rel;
            fileUnixUs[n] = fileUs;
            refIndex[n] = refIdx;
            n++;
        }
    }

    /** Growable int buffer used while extracting a playback slice. */
    private static final class IntGrow {
        int[] a;
        int size;

        IntGrow(int capacityHint) {
            a = new int[Math.max(16, capacityHint)];
        }

        void add(int v) {
            if (size == a.length) {
                a = Arrays.copyOf(a, a.length * 2);
            }
            a[size++] = v;
        }

        int[] toArray() {
            return size == a.length ? a : Arrays.copyOf(a, size);
        }
    }

    /**
     * Packet payload location. For polarity packets, {@link #unixStart}/{@link #unixEnd}
     * are relative µs after indexing (unwrapped / monotonic);
     * {@link #firstEventIndex} is the global event offset.
     * {@link #wrapOffset} is added to file Unix timestamps when decoding events.
     */
    private static final class PacketRef {
        final long payloadOffset;
        final int payloadSize;
        final long unixStart;
        final long unixEnd;
        final long numElements;
        final long firstEventIndex;
        /** Add to {@code event.timestamp() - baseUnixUs} (0 unless the file wrapped). */
        final long wrapOffset;
        final int streamId;

        PacketRef(long payloadOffset, int payloadSize, long unixStart, long unixEnd,
                long numElements, long firstEventIndex) {
            this(payloadOffset, payloadSize, unixStart, unixEnd, numElements, firstEventIndex, 0L, 0);
        }

        PacketRef(long payloadOffset, int payloadSize, long unixStart, long unixEnd,
                long numElements, long firstEventIndex, long wrapOffset) {
            this(payloadOffset, payloadSize, unixStart, unixEnd, numElements, firstEventIndex, wrapOffset, 0);
        }

        PacketRef(long payloadOffset, int payloadSize, long unixStart, long unixEnd,
                long numElements, long firstEventIndex, long wrapOffset, int streamId) {
            this.payloadOffset = payloadOffset;
            this.payloadSize = payloadSize;
            this.unixStart = unixStart;
            this.unixEnd = unixEnd;
            this.numElements = numElements;
            this.firstEventIndex = firstEventIndex;
            this.wrapOffset = wrapOffset;
            this.streamId = streamId;
        }
    }
}
