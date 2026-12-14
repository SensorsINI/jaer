package net.sf.jaer.eventio.aedat4;

import com.google.flatbuffers.FlatBufferBuilder;
import eu.seebetter.ini.chips.davis.imu.IMUSample;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.event.ApsDvsEvent;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.FramePacket;
import net.sf.jaer.event.ImuPacket;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.event.PacketType;
import net.sf.jaer.event.PolarityEvent;
import net.sf.jaer.event.TypedDataPacket;
import net.sf.jaer.eventio.RecordingConfigurationSnapshot;
import net.sf.jaer.eventio.aedat4.dv.CompressionType;
import net.sf.jaer.eventio.aedat4.dv.Frame;
import net.sf.jaer.eventio.aedat4.dv.FrameFormat;
import net.sf.jaer.eventio.aedat4.dv.FrameSource;
import net.sf.jaer.eventio.aedat4.dv.IMU;
import net.sf.jaer.eventio.aedat4.dv.IMUPacket;
import net.sf.jaer.eventio.aedat4.dv.IOHeader;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.util.EngineeringFormat;

/** Writes AEDAT-4 files with DV-compatible FlatBuffers packets and optional LZ4/ZSTD compression. */
public class Aedat4FileOutputStream implements Closeable {

    private static final Logger log = Logger.getLogger("net.sf.jaer");

    public static final byte[] VERSION_LINE = new byte[]{'#', '!', 'A', 'E', 'R', '-', 'D', 'A', 'T', '4', '.', '0', '\r', '\n'};
    public static final int STREAM_EVENTS = 0;
    public static final int STREAM_FRAMES = 1;
    public static final int STREAM_IMU = 2;

    private final FileOutputStream outputStream;
    private final FileChannel channel;
    private final AEChip chip;
    private final int compression;
    /**
     * Polarity FileDataTable rows close on this much event time (10 Hz).
     * The view-loop rate does not set the row rate. Frames and IMU are not delayed.
     */
    static final long EVENT_PACKET_INTERVAL_US = 100_000L;
    /**
     * Backward step that ends the open event row. A timestamp reset (the clock
     * zeroed just as recording starts) must not share a packet with the previous
     * clock: FileDataTable min/max would smear those events across the gap and
     * the playback thumb would race through it.
     * <p>
     * DAVIS readout is not strictly monotonic. A live NRV+DAVIS recording showed
     * backward steps of 1–32 ms on almost every packet. A 1 ms threshold treated
     * each of those as a reset, dropped the open row, and logged thousands of
     * warnings. A real reset jumps by seconds. This matches the reader's 1 s
     * packet-end clamp. 32-bit wraps are already unwrapped in {@link #toUnixUs(int)}.
     */
    static final long TIMESTAMP_BACKWARD_BREAK_US = 1_000_000L;
    /**
     * One polarity row is closed early at this many events so a bright 100 ms
     * slice cannot grow a single FlatBuffer without bound. Playback reads at
     * most this many events from one packet.
     */
    private static final int EVENT_PACKET_EVENT_CAP = 1 << 20;
    /** {@link Aedat4LossyTimeBins#SHIFT_OFF} or the right-shift for LBEV event packets. */
    private final int lossyTimeShift;
    /** Version-2 LBEV records: one On count and one Off count per pixel. */
    private final boolean lossyCollapsePolarities;
    private final Aedat4LossyTimeBins.Accumulator[] lossyAcc;
    private final RecordingConfigurationSnapshot snapshot;
    private final List<Aedat4CameraTrack> tracks;
    private Aedat4CameraTrack currentTrack;
    private final long baseUs;
    /** Recording-site zone written into {@code jAERRecording}; display only. */
    private final java.time.ZoneId recordingTimeZone;
    private final List<DataDefinition> dataDefinitions = new ArrayList<>();
    private final long headerPosition;
    private byte[] headerBytes;
    private boolean closed;
    /**
     * Camera timestamps are 32-bit µs; add 2^32 on wrap so AEDAT-4 Unix times
     * stay monotonic (12 h recordings). Per-camera unwrap lives on each
     * {@link Aedat4CameraTrack}.
     */
    /** Uncompressed FlatBuffer packet payload bytes (before LZ4/ZSTD). */
    private long uncompressedPayloadBytes;
    /** Compressed packet payload bytes written to the file (same as uncompressed if NONE). */
    private long compressedPayloadBytes;
    /**
     * Running totals. {@code dataDefinitions} is one row per packet (millions on
     * a long recording); scanning it on every progress tick is quadratic.
     */
    private long eventsWritten;
    private long framesWritten;
    private long imuSamplesWritten;
    private long[] evTimestamps;
    /** Last WARNING for a packet rewound under the writer. */
    private long livePacketRewindLogMs;
    /**
     * Test hook. Runs after the size snapshot and before the copy loop so a
     * test can zero {@code size} the way a USB timestamp reset does.
     */
    static volatile Runnable beforeEventCopy;
    private short[] evXs;
    private short[] evYs;
    private boolean[] evPolarities;
    /** Per-track start of the open 100 ms polarity row, or {@link Long#MIN_VALUE}. */
    private long[] eventWindowStartUs = new long[0];
    /** Last Unix µs accepted into the open lossy row, or {@link Long#MIN_VALUE}. */
    private long[] lossyLastUs = new long[0];
    /** True after this track has committed at least one EVTS packet. */
    private boolean[] eventPacketCommitted = new boolean[0];
    private int[] pendingCount = new int[0];
    private long[][] pendingTs = new long[0][];
    private short[][] pendingX = new short[0][];
    private short[][] pendingY = new short[0][];
    private boolean[][] pendingOn = new boolean[0][];
    private FlatBufferBuilder eventBuilder;
    private final ByteBuffer packetHeader;
    /** Polarity Unix-µs range of the bundle currently being written (for IMU align). */
    private long bundlePolarityUnix0;
    private long bundlePolarityUnix1;
    private boolean bundleHasPolarityTimes;
    private boolean loggedImuTimestampRebase;

    public Aedat4FileOutputStream(File file, AEChip chip) throws IOException {
        this(new FileOutputStream(file), chip, CompressionType.LZ4,
                System.currentTimeMillis() * 1000L, null, true);
    }

    public Aedat4FileOutputStream(File file, AEChip chip, int compression) throws IOException {
        this(new FileOutputStream(file), chip, compression,
                System.currentTimeMillis() * 1000L, null, true);
    }

    public Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip) throws IOException {
        this(outputStream, chip, CompressionType.LZ4);
    }

    public Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression) throws IOException {
        this(outputStream, chip, compression, System.currentTimeMillis() * 1000L, null, false);
    }

    /**
     * @param baseUnixUs AEDAT-4 packet timestamps are Unix µs; playback stores
     *                   relative µs. Pass the source file's
     *                   {@code getAbsoluteStartingTimeMs() * 1000} to keep the
     *                   original timeline, or {@code <= 0} for wall-clock now.
     */
    public Aedat4FileOutputStream(File file, AEChip chip, int compression, long baseUnixUs) throws IOException {
        this(file, chip, compression, baseUnixUs, null);
    }

    /**
     * @param recordingTimeZone site zone of the source recording ({@code +02:00}
     *                          from a jAER filename). {@code null} uses this JVM's zone.
     */
    public Aedat4FileOutputStream(File file, AEChip chip, int compression, long baseUnixUs,
            java.time.ZoneId recordingTimeZone) throws IOException {
        this(file, chip, compression, baseUnixUs, recordingTimeZone, Aedat4LossyTimeBins.SHIFT_OFF);
    }

    /**
     * @param lossyTimeShift {@link Aedat4LossyTimeBins#SHIFT_OFF} for DV events,
     *                       otherwise right-shift bits (10 ≈ 1 ms) for LBEV payloads
     */
    public Aedat4FileOutputStream(File file, AEChip chip, int compression, long baseUnixUs,
            java.time.ZoneId recordingTimeZone, int lossyTimeShift) throws IOException {
        this(file, chip, compression, baseUnixUs, recordingTimeZone, lossyTimeShift, false);
    }

    /**
     * @param collapsePolarities pack On and Off of one pixel into one record.
     *                           Ignored when {@code lossyTimeShift} is off.
     */
    public Aedat4FileOutputStream(File file, AEChip chip, int compression, long baseUnixUs,
            java.time.ZoneId recordingTimeZone, int lossyTimeShift, boolean collapsePolarities) throws IOException {
        this(new FileOutputStream(file), chip, compression, baseUnixUs, null, true, null, recordingTimeZone,
                lossyTimeShift, collapsePolarities);
    }

    /**
     * Muxed cameras in one file. {@code tracks} are frozen (source labels, sizes,
     * stream bases {@code 3i}). Shared {@code baseUnixUs} and recording zone.
     */
    public Aedat4FileOutputStream(File file, List<Aedat4CameraTrack> tracks, int compression,
            long baseUnixUs, java.time.ZoneId recordingTimeZone, int lossyTimeShift,
            boolean collapsePolarities) throws IOException {
        this(new FileOutputStream(file),
                tracks == null || tracks.isEmpty() ? null : tracks.get(0).chip,
                compression, baseUnixUs, firstSnapshot(tracks), true, tracks, recordingTimeZone,
                lossyTimeShift, collapsePolarities);
    }

    public Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression, long baseUnixUs)
            throws IOException {
        this(outputStream, chip, compression, baseUnixUs, null, false);
    }

    /**
     * Explicit-snapshot constructor. The snapshot is reused verbatim for the open
     * and close IOHeader rebuild so the serialized header size stays stable even
     * if live preferences change after recording begins, and so the recorded
     * configuration reflects the immutable recording-start values.
     *
     * @param outputStream the file to write to
     * @param chip the chip (geometry/source metadata)
     * @param compression desired compatibility compression
     * @param snapshot the frozen recording-start configuration; if {@code null}
     *                 it is captured once here from the chip, never reread later
     * @throws IOException if the file cannot be written
     */
    public Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression,
            RecordingConfigurationSnapshot snapshot) throws IOException {
        this(outputStream, chip, compression, snapshot, Aedat4LossyTimeBins.SHIFT_OFF);
    }

    /**
     * @param lossyTimeShift {@link Aedat4LossyTimeBins#SHIFT_OFF} or the LBEV right-shift
     */
    public Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression,
            RecordingConfigurationSnapshot snapshot, int lossyTimeShift) throws IOException {
        this(outputStream, chip, compression, snapshot, lossyTimeShift, false);
    }

    public Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression,
            RecordingConfigurationSnapshot snapshot, int lossyTimeShift, boolean collapsePolarities) throws IOException {
        this(outputStream, chip, compression, System.currentTimeMillis() * 1000L, snapshot, false, null, null,
                lossyTimeShift, collapsePolarities);
    }

    /**
     * Same as {@link #Aedat4FileOutputStream(FileOutputStream, AEChip, int, RecordingConfigurationSnapshot)}
     * with an explicit Unix-µs origin (VCR cassette roll must reuse the session origin).
     */
    public Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression,
            RecordingConfigurationSnapshot snapshot, long baseUnixUs) throws IOException {
        this(outputStream, chip, compression, baseUnixUs, snapshot, false, null);
    }

    /**
     * Muxed cameras sharing one file. Tracks must be frozen before this call
     * (snapshots, source labels, stream bases). Shared {@code baseUnixUs}.
     */
    public Aedat4FileOutputStream(FileOutputStream outputStream, List<Aedat4CameraTrack> tracks, int compression,
            long baseUnixUs) throws IOException {
        this(outputStream, tracks, compression, baseUnixUs, Aedat4LossyTimeBins.SHIFT_OFF);
    }

    public Aedat4FileOutputStream(FileOutputStream outputStream, List<Aedat4CameraTrack> tracks, int compression,
            long baseUnixUs, int lossyTimeShift) throws IOException {
        this(outputStream, tracks, compression, baseUnixUs, lossyTimeShift, false);
    }

    public Aedat4FileOutputStream(FileOutputStream outputStream, List<Aedat4CameraTrack> tracks, int compression,
            long baseUnixUs, int lossyTimeShift, boolean collapsePolarities) throws IOException {
        this(outputStream, tracks == null || tracks.isEmpty() ? null : tracks.get(0).chip, compression,
                baseUnixUs, firstSnapshot(tracks), false, tracks, null, lossyTimeShift, collapsePolarities);
    }

    private static RecordingConfigurationSnapshot firstSnapshot(List<Aedat4CameraTrack> tracks) {
        if (tracks == null || tracks.isEmpty()) {
            return null;
        }
        return tracks.get(0).snapshot;
    }

    private Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression,
            long baseUnixUs, RecordingConfigurationSnapshot snapshot, boolean closeOnInitializationFailure)
            throws IOException {
        this(outputStream, chip, compression, baseUnixUs, snapshot, closeOnInitializationFailure, null, null);
    }

    private Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression,
            long baseUnixUs, RecordingConfigurationSnapshot snapshot, boolean closeOnInitializationFailure,
            List<Aedat4CameraTrack> suppliedTracks)
            throws IOException {
        this(outputStream, chip, compression, baseUnixUs, snapshot, closeOnInitializationFailure, suppliedTracks, null,
                Aedat4LossyTimeBins.SHIFT_OFF);
    }

    private Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression,
            long baseUnixUs, RecordingConfigurationSnapshot snapshot, boolean closeOnInitializationFailure,
            List<Aedat4CameraTrack> suppliedTracks, java.time.ZoneId recordingTimeZone)
            throws IOException {
        this(outputStream, chip, compression, baseUnixUs, snapshot, closeOnInitializationFailure, suppliedTracks,
                recordingTimeZone, Aedat4LossyTimeBins.SHIFT_OFF);
    }

    private Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression,
            long baseUnixUs, RecordingConfigurationSnapshot snapshot, boolean closeOnInitializationFailure,
            List<Aedat4CameraTrack> suppliedTracks, java.time.ZoneId recordingTimeZone, int lossyTimeShift)
            throws IOException {
        this(outputStream, chip, compression, baseUnixUs, snapshot, closeOnInitializationFailure, suppliedTracks,
                recordingTimeZone, lossyTimeShift, false);
    }

    private Aedat4FileOutputStream(FileOutputStream outputStream, AEChip chip, int compression,
            long baseUnixUs, RecordingConfigurationSnapshot snapshot, boolean closeOnInitializationFailure,
            List<Aedat4CameraTrack> suppliedTracks, java.time.ZoneId recordingTimeZone, int lossyTimeShift,
            boolean collapsePolarities)
            throws IOException {
        this.outputStream = outputStream;
        this.channel = outputStream.getChannel();
        this.chip = chip;
        this.compression = Aedat4Compression.clamp(compression);
        this.lossyTimeShift = lossyTimeShift < 0
                ? Aedat4LossyTimeBins.SHIFT_OFF
                : Aedat4LossyTimeBins.clampShift(lossyTimeShift);
        this.lossyCollapsePolarities = this.lossyTimeShift >= 0 && collapsePolarities;
        this.baseUs = baseUnixUs > 0 ? baseUnixUs : System.currentTimeMillis() * 1000L;
        this.recordingTimeZone = recordingTimeZone != null ? recordingTimeZone : java.time.ZoneId.systemDefault();
        ByteBuffer initializedPacketHeader;
        long initializedHeaderPosition;
        RecordingConfigurationSnapshot initializedSnapshot;
        List<Aedat4CameraTrack> initializedTracks;
        try {
            initializedSnapshot =
                    snapshot != null ? snapshot : RecordingConfigurationSnapshot.captureFromChip(chip);
            if (suppliedTracks != null && !suppliedTracks.isEmpty()) {
                initializedTracks = Collections.unmodifiableList(new ArrayList<>(suppliedTracks));
            } else {
                initializedTracks = Collections.singletonList(
                        new Aedat4CameraTrack(chip,
                                chip == null ? "jAER" : chip.getClass().getSimpleName(),
                                initializedSnapshot, 0));
            }
            this.tracks = initializedTracks;
            this.currentTrack = initializedTracks.get(0);
            this.snapshot = initializedSnapshot;
            int nTracks = initializedTracks.size();
            this.eventWindowStartUs = new long[nTracks];
            Arrays.fill(this.eventWindowStartUs, Long.MIN_VALUE);
            this.lossyLastUs = new long[nTracks];
            Arrays.fill(this.lossyLastUs, Long.MIN_VALUE);
            this.eventPacketCommitted = new boolean[nTracks];
            this.pendingCount = new int[nTracks];
            this.pendingTs = new long[nTracks][];
            this.pendingX = new short[nTracks][];
            this.pendingY = new short[nTracks][];
            this.pendingOn = new boolean[nTracks][];
            if (this.lossyTimeShift >= 0) {
                Aedat4LossyTimeBins.Accumulator[] acc = new Aedat4LossyTimeBins.Accumulator[initializedTracks.size()];
                for (int i = 0; i < acc.length; i++) {
                    acc[i] = new Aedat4LossyTimeBins.Accumulator(this.lossyTimeShift, this.lossyCollapsePolarities);
                }
                this.lossyAcc = acc;
            } else {
                this.lossyAcc = null;
            }
            initializedPacketHeader = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN);
            channel.write(ByteBuffer.wrap(VERSION_LINE));
            initializedHeaderPosition = channel.position();
            // FlatBuffers omits dataTablePosition when it equals the default (-1). Use a
            // non-default sentinel so the field is always present and close() can patch
            // the same-sized IOHeader with the real FileDataTable offset.
            headerBytes = buildIOHeader(DATA_TABLE_POSITION_PENDING, initializedSnapshot);
            channel.write(ByteBuffer.wrap(headerBytes));
        } catch (IOException | RuntimeException failure) {
            if (closeOnInitializationFailure) {
                try {
                    outputStream.close();
                } catch (IOException | RuntimeException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            throw failure;
        }
        this.packetHeader = initializedPacketHeader;
        this.headerPosition = initializedHeaderPosition;
    }

    /** Sentinel written at open; replaced on {@link #close()} with the real table offset. */
    private static final long DATA_TABLE_POSITION_PENDING = -2L;

    public int getCompression() {
        return compression;
    }

    /** {@link Aedat4LossyTimeBins#SHIFT_OFF} when event packets are DV FlatBuffers. */
    public int getLossyTimeShift() {
        return lossyTimeShift;
    }

    /** True when EVTS records store On and Off counts together. */
    public boolean isLossyCollapsePolarities() {
        return lossyCollapsePolarities;
    }

    public boolean hasOpenLossyBin() {
        if (pendingCount != null) {
            for (int n : pendingCount) {
                if (n > 0) {
                    return true;
                }
            }
        }
        if (lossyAcc == null) {
            return false;
        }
        for (Aedat4LossyTimeBins.Accumulator acc : lossyAcc) {
            if (acc != null && acc.hasPending()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Write polarity rows still held for the 100 ms window, so a following
     * copied packet stays after them.
     */
    public synchronized void flushOpenLossyBins() throws IOException {
        if (lossyAcc != null) {
            for (int i = 0; i < lossyAcc.length; i++) {
                flushLossy(i);
            }
        }
        flushPendingRaw();
    }

    /** Unix-µs origin used by {@code toUnixUs}; keep this across VCR cassette rolls. */
    public long getBaseUnixUs() {
        return baseUs;
    }

    /**
     * Same Unix µs written on EVTS packets for this chip timestamp. Uses the
     * track's current wrap offset and does not advance unwrap state.
     */
    public long cameraTimestampToUnixUs(int cameraTimestampUs) {
        return cameraTimestampToUnixUs(cameraTimestampUs, 0);
    }

    public long cameraTimestampToUnixUs(int cameraTimestampUs, int trackIndex) {
        synchronized (this) {
            if (tracks == null || tracks.isEmpty()) {
                return baseUs + (cameraTimestampUs & 0xffffffffL);
            }
            if (trackIndex < 0 || trackIndex >= tracks.size()) {
                trackIndex = 0;
            }
            Aedat4CameraTrack t = tracks.get(trackIndex);
            return baseUs + (cameraTimestampUs & 0xffffffffL) + t.unwrapper.wrapOffset();
        }
    }

    public long getEventsWritten() {
        return eventsWritten;
    }

    public long getFramesWritten() {
        return framesWritten;
    }

    public long getImuSamplesWritten() {
        return imuSamplesWritten;
    }

    public int getTrackCount() {
        return tracks.size();
    }

    public List<Aedat4CameraTrack> getTracks() {
        return tracks;
    }

    /** Writes all packets; includes polarity events marked filteredOut. */
    public synchronized void writeBundle(PacketBundle bundle) throws IOException {
        writeBundle(bundle, false);
    }

    /**
     * @param skipFilteredOut if true, omit events with {@link BasicEvent#isFilteredOut()}
     *                        (STCF etc.). Uses {@link EventPacket#iterator()} which
     *                        skips those events; {@link EventPacket#getSize()} still
     *                        counts them.
     */
    public synchronized void writeBundle(PacketBundle bundle, boolean skipFilteredOut) throws IOException {
        writeBundle(bundle, skipFilteredOut, 0);
    }

    /**
     * Write a camera's {@link PacketBundle} onto that track's EVTS/FRME/IMUS IDs.
     */
    public synchronized void writeBundle(PacketBundle bundle, boolean skipFilteredOut, int trackIndex)
            throws IOException {
        if (bundle == null || bundle.isEmpty()) {
            return;
        }
        if (trackIndex < 0 || trackIndex >= tracks.size()) {
            throw new IllegalArgumentException("AEDAT-4 track index " + trackIndex
                    + " out of range 0.." + (tracks.size() - 1));
        }
        currentTrack = tracks.get(trackIndex);
        bundleHasPolarityTimes = false;
        for (TypedDataPacket packet : bundle) {
            if (packet == null || packet.isEmpty()) {
                continue;
            }
            if (packet.getPacketType() == PacketType.POLARITY && packet instanceof net.sf.jaer.event.EventPacket) {
                writeEventPacket((net.sf.jaer.event.EventPacket<?>) packet, skipFilteredOut);
            } else if (packet instanceof FramePacket) {
                writeFramePacket((FramePacket) packet);
            } else if (packet instanceof ImuPacket) {
                writeImuPacket((ImuPacket) packet);
            }
        }
    }

    private void writeEventPacket(net.sf.jaer.event.EventPacket<?> packet, boolean skipFilteredOut)
            throws IOException {
        final int size = packet.getSize();
        if (size == 0) {
            return;
        }
        Runnable hook = beforeEventCopy;
        if (hook != null) {
            hook.run();
        }
        evTimestamps = ensureLongs(evTimestamps, size);
        evXs = ensureShorts(evXs, size);
        evYs = ensureShorts(evYs, size);
        evPolarities = ensureBooleans(evPolarities, size);
        int n = 0;
        boolean rewound = false;
        IndexOutOfBoundsException rewindFailure = null;
        try {
            if (skipFilteredOut) {
                // Same as display / reconstructRawPacket: iterator skips filteredOut.
                // InItr snapshots the array, so a later size=0 does not throw here.
                for (BasicEvent event : packet) {
                    n = appendPolarityEvent(event, evTimestamps, evXs, evYs, evPolarities, n);
                }
            } else {
                // getEvent checks the live size. USB timestamp reset calls outputIterator(),
                // which sets size to 0 on this same EventPacket while the loop is running.
                for (int k = 0; k < size; k++) {
                    if (k >= packet.getSize()) {
                        rewound = true;
                        break;
                    }
                    n = appendPolarityEvent(packet.getEvent(k), evTimestamps, evXs, evYs, evPolarities, n);
                }
            }
        } catch (IndexOutOfBoundsException ex) {
            rewound = true;
            rewindFailure = ex;
        }
        if (rewound) {
            // Pre-reset events. Drop the copy so the file starts on the new clock.
            noteLivePacketRewound(size, n, rewindFailure);
            return;
        }
        if (n == 0) {
            return;
        }
        if (lossyTimeShift >= 0) {
            writeLossyEvents(n);
            return;
        }
        writeRawEvents(n);
    }

    /**
     * USB readers reuse one {@link net.sf.jaer.event.EventPacket} per pool slot.
     * Timestamp zero calls {@code outputIterator()}, which sets {@code size} to 0
     * on that packet. Drop the slice instead of killing the writer.
     */
    private void noteLivePacketRewound(int capturedSize, int copied, IndexOutOfBoundsException ex) {
        long now = System.currentTimeMillis();
        if (now - livePacketRewindLogMs < 2000L) {
            return;
        }
        livePacketRewindLogMs = now;
        String msg = String.format(
                "AEDAT-4 skipped a polarity packet rewound during write (copied %,d of %,d); recording continues",
                copied, capturedSize);
        if (ex != null) {
            log.log(Level.WARNING, msg, ex);
        } else {
            log.warning(msg);
        }
    }

    private void writeRawEvents(int n) throws IOException {
        int trackPos = trackIndex();
        long notedLo = evTimestamps[0];
        long notedHi = evTimestamps[0];
        for (int i = 0; i < n; i++) {
            long t = evTimestamps[i];
            if (t < notedLo) {
                notedLo = t;
            }
            if (t > notedHi) {
                notedHi = t;
            }
            appendRaw(trackPos, t, evXs[i], evYs[i], evPolarities[i]);
        }
        noteBundlePolarityUnix(notedLo, notedHi);
    }

    /**
     * Hold events until {@link #EVENT_PACKET_INTERVAL_US} of event time has passed
     * since the first event in the open row, or the clock steps backward.
     */
    private void appendRaw(int trackPos, long timestampUs, short x, short y, boolean on) throws IOException {
        int held = pendingCount[trackPos];
        if (held > 0 && isBackwardTimestampBreak(pendingTs[trackPos][held - 1], timestampUs)) {
            breakOpenEventRow(trackPos, held, pendingTs[trackPos][held - 1], timestampUs);
            held = 0;
        }
        long start = eventWindowStartUs[trackPos];
        if (held > 0 && (timestampUs - start >= EVENT_PACKET_INTERVAL_US || held >= EVENT_PACKET_EVENT_CAP)) {
            flushRaw(trackPos);
            held = 0;
        }
        ensurePending(trackPos, held + 1);
        if (held == 0) {
            eventWindowStartUs[trackPos] = timestampUs;
        }
        pendingTs[trackPos][held] = timestampUs;
        pendingX[trackPos][held] = x;
        pendingY[trackPos][held] = y;
        pendingOn[trackPos][held] = on;
        pendingCount[trackPos] = held + 1;
    }

    private void ensurePending(int trackPos, int needed) {
        long[] ts = pendingTs[trackPos];
        if (ts != null && ts.length >= needed) {
            return;
        }
        int cap = ts == null ? Math.max(needed, 256) : ts.length;
        while (cap < needed) {
            cap = cap < (1 << 20) ? cap << 1 : cap + (1 << 20);
        }
        pendingTs[trackPos] = growLong(ts, cap);
        pendingX[trackPos] = growShort(pendingX[trackPos], cap);
        pendingY[trackPos] = growShort(pendingY[trackPos], cap);
        pendingOn[trackPos] = growBool(pendingOn[trackPos], cap);
    }

    private static long[] growLong(long[] src, int cap) {
        long[] dst = new long[cap];
        if (src != null) {
            System.arraycopy(src, 0, dst, 0, src.length);
        }
        return dst;
    }

    private static short[] growShort(short[] src, int cap) {
        short[] dst = new short[cap];
        if (src != null) {
            System.arraycopy(src, 0, dst, 0, src.length);
        }
        return dst;
    }

    private static boolean[] growBool(boolean[] src, int cap) {
        boolean[] dst = new boolean[cap];
        if (src != null) {
            System.arraycopy(src, 0, dst, 0, src.length);
        }
        return dst;
    }

    private void flushPendingRaw() throws IOException {
        for (int i = 0; i < pendingCount.length; i++) {
            if (pendingCount[i] > 0) {
                flushRaw(i);
            }
        }
    }

    private void flushRaw(int trackPos) throws IOException {
        int n = pendingCount[trackPos];
        if (n <= 0) {
            return;
        }
        long[] ts = pendingTs[trackPos];
        long tMin = ts[0];
        long tMax = ts[0];
        for (int i = 1; i < n; i++) {
            long t = ts[i];
            if (t < tMin) {
                tMin = t;
            }
            if (t > tMax) {
                tMax = t;
            }
        }
        int minCap = Math.max(1024, n * 16 + 64);
        if (eventBuilder == null) {
            eventBuilder = new FlatBufferBuilder(minCap);
        } else {
            eventBuilder.clear();
        }
        int vector = net.sf.jaer.eventio.aedat4.dv.EventPacket.createElementsVector(
                eventBuilder, ts, pendingX[trackPos], pendingY[trackPos], pendingOn[trackPos], n);
        int root = net.sf.jaer.eventio.aedat4.dv.EventPacket.createEventPacket(eventBuilder, vector);
        eventBuilder.finishSizePrefixed(root, "EVTS");
        byte[] payload = eventBuilder.sizedByteArray();
        writePacket(tracks.get(trackPos).eventsStreamId(), payload, n, tMin, tMax);
        pendingCount[trackPos] = 0;
        eventWindowStartUs[trackPos] = Long.MIN_VALUE;
        eventPacketCommitted[trackPos] = true;
    }

    /** True when {@code timestampUs} is a reset, not the next sample on {@code lastUs}. */
    static boolean isBackwardTimestampBreak(long lastUs, long timestampUs) {
        return lastUs - timestampUs > TIMESTAMP_BACKWARD_BREAK_US;
    }

    /**
     * A backward step before the first committed packet is the pre-zero tail
     * (recording started, then the clock was zeroed within the same 100 ms row).
     * Drop it so the file starts on the new clock. After a packet is on disk,
     * close that packet so its FileDataTable span stays on one clock.
     */
    private void breakOpenEventRow(int trackPos, int held, long lastUs, long timestampUs) throws IOException {
        long jumpUs = lastUs - timestampUs;
        if (!eventPacketCommitted[trackPos]) {
            long rowUs = eventWindowStartUs[trackPos] == Long.MIN_VALUE
                    ? 0L : lastUs - eventWindowStartUs[trackPos];
            log.warning(String.format(
                    "AEDAT-4 dropped %,d buffered events (%.3f ms) at a timestamp reset of %.3f s; file starts on the new clock",
                    held, rowUs / 1e3, jumpUs / 1e6));
            pendingCount[trackPos] = 0;
            eventWindowStartUs[trackPos] = Long.MIN_VALUE;
            return;
        }
        log.warning(String.format(
                "AEDAT-4 timestamp went backward %.3f s; closing the open packet before the reset",
                jumpUs / 1e6));
        flushRaw(trackPos);
    }

    private void writeLossyEvents(int n) throws IOException {
        int trackPos = trackIndex();
        Aedat4LossyTimeBins.Accumulator acc = lossyAcc[trackPos];
        long notedLo = Long.MAX_VALUE;
        long notedHi = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            long q = Aedat4LossyTimeBins.quantizeUnixUs(evTimestamps[i], lossyTimeShift);
            long last = lossyLastUs[trackPos];
            if (last != Long.MIN_VALUE && isBackwardTimestampBreak(last, q)) {
                breakOpenLossyRow(trackPos, last, q);
                acc = lossyAcc[trackPos];
            }
            long start = eventWindowStartUs[trackPos];
            if (start != Long.MIN_VALUE && q - start >= EVENT_PACKET_INTERVAL_US) {
                flushLossy(trackPos);
                acc = lossyAcc[trackPos];
            }
            acc.add(evTimestamps[i], evXs[i], evYs[i], evPolarities[i]);
            lossyLastUs[trackPos] = q;
            if (eventWindowStartUs[trackPos] == Long.MIN_VALUE) {
                eventWindowStartUs[trackPos] = q;
            }
            if (q < notedLo) {
                notedLo = q;
            }
            if (q > notedHi) {
                notedHi = q;
            }
        }
        if (n > 0) {
            noteBundlePolarityUnix(notedLo, notedHi);
        }
    }

    private void flushLossy(int trackPos) throws IOException {
        Aedat4LossyTimeBins.Encoded encoded = lossyAcc[trackPos].finish();
        eventWindowStartUs[trackPos] = Long.MIN_VALUE;
        if (encoded == null) {
            return;
        }
        writePacket(tracks.get(trackPos).eventsStreamId(), encoded.payload, encoded.expanded,
                encoded.tMin, encoded.tMax);
        eventPacketCommitted[trackPos] = true;
        lossyLastUs[trackPos] = Long.MIN_VALUE;
    }

    /** Same split as {@link #breakOpenEventRow} for an open lossy time-bin row. */
    private void breakOpenLossyRow(int trackPos, long lastUs, long timestampUs) throws IOException {
        long jumpUs = lastUs - timestampUs;
        if (!eventPacketCommitted[trackPos]) {
            log.warning(String.format(
                    "AEDAT-4 dropped the open lossy event row at a timestamp reset of %.3f s; file starts on the new clock",
                    jumpUs / 1e6));
            lossyAcc[trackPos] = new Aedat4LossyTimeBins.Accumulator(lossyTimeShift, lossyCollapsePolarities);
            eventWindowStartUs[trackPos] = Long.MIN_VALUE;
            lossyLastUs[trackPos] = Long.MIN_VALUE;
            return;
        }
        log.warning(String.format(
                "AEDAT-4 timestamp went backward %.3f s; closing the open lossy packet before the reset",
                jumpUs / 1e6));
        flushLossy(trackPos);
    }

    private int trackIndex() {
        int i = tracks.indexOf(currentTrack);
        return i < 0 ? 0 : i;
    }

    private void noteBundlePolarityUnix(long t0, long t1) {
        long lo = Math.min(t0, t1);
        long hi = Math.max(t0, t1);
        if (!bundleHasPolarityTimes) {
            bundlePolarityUnix0 = lo;
            bundlePolarityUnix1 = hi;
            bundleHasPolarityTimes = true;
            return;
        }
        if (lo < bundlePolarityUnix0) {
            bundlePolarityUnix0 = lo;
        }
        if (hi > bundlePolarityUnix1) {
            bundlePolarityUnix1 = hi;
        }
    }

    private int appendPolarityEvent(BasicEvent event, long[] timestamps, short[] xs, short[] ys,
            boolean[] polarities, int n) {
        if (event == null) {
            return n;
        }
        if (event instanceof ApsDvsEvent) {
            ApsDvsEvent aps = (ApsDvsEvent) event;
            if (aps.isApsData() || aps.isImuSample()) {
                return n;
            }
        }
        timestamps[n] = toUnixUs(event.timestamp);
        xs[n] = event.x;
        ys[n] = event.y;
        polarities[n] = !(event instanceof PolarityEvent)
                || ((PolarityEvent) event).polarity == PolarityEvent.Polarity.On;
        return n + 1;
    }

    private void writeFramePacket(FramePacket packet) throws IOException {
        short[] pixels = packet.getPixels();
        if (pixels == null) {
            return;
        }
        byte format;
        byte[] pixelBytes;
        if (packet.getColorMode() == FramePacket.ColorMode.RGB) {
            format = FrameFormat.OPENCV_8U_C3;
            pixelBytes = rgbShortsToBgr8(pixels);
        } else if (packet.getColorMode() == FramePacket.ColorMode.RGBA) {
            format = FrameFormat.OPENCV_8U_C4;
            pixelBytes = rgbaShortsToBgra8(pixels);
        } else {
            format = FrameFormat.OPENCV_16U_C1;
            pixelBytes = new byte[pixels.length * 2];
            for (int i = 0, j = 0; i < pixels.length; i++) {
                int value = pixels[i] & 0xffff;
                pixelBytes[j++] = (byte) value;
                pixelBytes[j++] = (byte) (value >>> 8);
            }
        }
        long start = toUnixUs(packet.getTimestampStartUs());
        long end = toUnixUs(packet.getTimestampEndUs());
        long midpoint = start + ((end - start) / 2);
        FlatBufferBuilder builder = new FlatBufferBuilder(Math.max(1024, pixelBytes.length + 128));
        int pixelsOffset = Frame.createPixelsVector(builder, pixelBytes);
        int root = Frame.createFrame(builder, midpoint, start, end, start, end, format,
                (short) packet.getWidth(), (short) packet.getHeight(), (short) 0, (short) 0, pixelsOffset,
                packet.getExposureUs(), FrameSource.SENSOR);
        builder.finishSizePrefixed(root, "FRME");
        writePacket(currentTrack.framesStreamId(), builder.sizedByteArray(), 1, start, end);
    }

    /** jAER RGB shorts (low 8 bits) → DV OpenCV BGR 8U_C3. */
    static byte[] rgbShortsToBgr8(short[] pixels) {
        byte[] out = new byte[pixels.length];
        for (int i = 0; i + 2 < pixels.length; i += 3) {
            out[i] = (byte) (pixels[i + 2] & 0xff);
            out[i + 1] = (byte) (pixels[i + 1] & 0xff);
            out[i + 2] = (byte) (pixels[i] & 0xff);
        }
        return out;
    }

    static byte[] rgbaShortsToBgra8(short[] pixels) {
        byte[] out = new byte[pixels.length];
        for (int i = 0; i + 3 < pixels.length; i += 4) {
            out[i] = (byte) (pixels[i + 2] & 0xff);
            out[i + 1] = (byte) (pixels[i + 1] & 0xff);
            out[i + 2] = (byte) (pixels[i] & 0xff);
            out[i + 3] = (byte) (pixels[i + 3] & 0xff);
        }
        return out;
    }

    private void writeImuPacket(ImuPacket packet) throws IOException {
        int n = packet.getSize();
        int[] offsets = new int[n];
        FlatBufferBuilder builder = new FlatBufferBuilder(Math.max(1024, n * 96));
        long[] unix = new long[n];
        for (int i = 0; i < n; i++) {
            unix[i] = toUnixUs(packet.get(i).getTimestampUs());
        }
        rebaseImuUnixOntoPolarity(unix);
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingLong(i -> unix[i]));
        long first = unix[order[0]];
        long last = unix[order[n - 1]];
        for (int k = 0; k < n; k++) {
            int i = order[k];
            IMUSample sample = packet.get(i);
            long timestamp = unix[i];
            offsets[k] = IMU.createIMU(builder, timestamp, sample.getTemperature(),
                    sample.getAccelX(), sample.getAccelY(), sample.getAccelZ(),
                    sample.getGyroTiltX(), sample.getGyroYawY(), sample.getGyroRollZ(),
                    0, 0, 0);
        }
        int vector = IMUPacket.createElementsVector(builder, offsets);
        int root = IMUPacket.createIMUPacket(builder, vector);
        builder.finishSizePrefixed(root, "IMUS");
        writePacket(currentTrack.imuStreamId(), builder.sizedByteArray(), n, first, last);
    }

    /**
     * Mini/Micro IMU is host-stamped (no device µs). Davis and classic
     * DVXplorer timestamp IMU on the same 1 µs tick as DVS — do not rebase.
     */
    static boolean imuHostStamped(AEChip chip) {
        return chip instanceof ch.unizh.ini.jaer.chip.retina.DVXplorerMicro;
    }

    /**
     * Mini/Micro IMU host timestamps can drift from DVS device time. Playback
     * only attaches IMU whose Unix times overlap the event window, so a
     * multi-minute offset looks like a frozen/missing IMU. Shift this packet
     * onto the polarity range, keeping inter-sample dt.
     */
    private void rebaseImuUnixOntoPolarity(long[] unix) {
        AEChip trackChip = currentTrack != null ? currentTrack.chip : chip;
        if (!imuHostStamped(trackChip) || !bundleHasPolarityTimes || unix == null || unix.length == 0) {
            return;
        }
        long imuLo = unix[0];
        long imuHi = unix[0];
        for (long t : unix) {
            if (t < imuLo) {
                imuLo = t;
            }
            if (t > imuHi) {
                imuHi = t;
            }
        }
        boolean overlap = imuLo <= bundlePolarityUnix1 && imuHi >= bundlePolarityUnix0;
        if (overlap) {
            return;
        }
        long shift = bundlePolarityUnix0 - imuLo;
        for (int i = 0; i < unix.length; i++) {
            unix[i] += shift;
        }
        if (!loggedImuTimestampRebase) {
            loggedImuTimestampRebase = true;
            log.info(String.format(
                    "AEDAT-4 Mini/Micro IMU timestamps did not overlap DVS (offset %.3fs); aligning IMU to event time for playback",
                    shift / 1e6));
        } else if (log.isLoggable(Level.FINE)) {
            log.fine(String.format("AEDAT-4 IMU timestamp rebase shift=%d us", shift));
        }
    }

    /**
     * Write an already-decoded FlatBuffer packet (Save As record-order copy).
     * Does not rebuild EVTS/FRME/IMUS contents or rebase timestamps.
     */
    public synchronized void writeCopiedPacket(int streamId, byte[] uncompressedPayload,
            long numElements, long timestampStart, long timestampEnd) throws IOException {
        if (uncompressedPayload == null || uncompressedPayload.length == 0 || numElements <= 0) {
            return;
        }
        writePacket(streamId, uncompressedPayload, numElements, timestampStart, timestampEnd);
    }

    /**
     * One FileDataTable row, published only after {@code channel.write} has returned.
     * Immutable snapshot element from {@link #copyLiveCatalog()}.
     */
    public static final class LiveCatalogEntry {
        public final long byteOffset;
        public final int streamId;
        public final int size;
        public final long numElements;
        public final long timestampStart;
        public final long timestampEnd;

        public LiveCatalogEntry(long byteOffset, int streamId, int size, long numElements,
                long timestampStart, long timestampEnd) {
            this.byteOffset = byteOffset;
            this.streamId = streamId;
            this.size = size;
            this.numElements = numElements;
            this.timestampStart = timestampStart;
            this.timestampEnd = timestampEnd;
        }
    }

    /**
     * Immutable copy of packets written so far. The on-disk FileDataTable is still
     * the close-time table ({@code dataTablePosition} stays at the pending sentinel).
     */
    public synchronized List<LiveCatalogEntry> copyLiveCatalog() {
        if (closed || dataDefinitions.isEmpty()) {
            return List.of();
        }
        ArrayList<LiveCatalogEntry> copy = new ArrayList<>(dataDefinitions.size());
        for (DataDefinition d : dataDefinitions) {
            copy.add(new LiveCatalogEntry(d.byteOffset, d.streamId, d.size, d.numElements,
                    d.timestampStart, d.timestampEnd));
        }
        return List.copyOf(copy);
    }

    private void writePacket(int streamId, byte[] payload, long numElements, long timestampStart, long timestampEnd) throws IOException {
        ByteBuffer toWrite = Aedat4Compression.compressDirect(payload, compression);
        uncompressedPayloadBytes += payload.length;
        int compressedLen = toWrite.remaining();
        compressedPayloadBytes += compressedLen;
        // DV FileDataTable offsets address the encoded payload, not its PacketHeader.
        long byteOffset = channel.position() + 8L;
        packetHeader.clear();
        packetHeader.putInt(streamId);
        packetHeader.putInt(compressedLen);
        packetHeader.flip();
        channel.write(packetHeader);
        channel.write(toWrite);
        dataDefinitions.add(new DataDefinition(byteOffset, streamId, compressedLen, numElements, timestampStart, timestampEnd));
        addStreamCount(streamId, numElements);
    }

    private void addStreamCount(int streamId, long numElements) {
        if (numElements <= 0) {
            return;
        }
        int rem = Math.floorMod(streamId, Aedat4CameraTrack.STREAMS_PER_CAMERA);
        if (rem == 0) {
            eventsWritten += numElements;
        } else if (rem == 1) {
            framesWritten += numElements;
        } else if (rem == 2) {
            imuSamplesWritten += numElements;
        }
    }

    /**
     * Camera / packet timestamps are 32-bit µs. Sign-extending them to long
     * made Unix times jump backward every ~35.8 min. Treat as unsigned 32-bit
     * and add 2^32 on wrap so DV-compatible Unix µs stay monotonic.
     */
    private long toUnixUs(int relativeUs) {
        return baseUs + currentTrack.unwrapper.unwrapUnsigned32(relativeUs);
    }

    private long toUnixUs(long relativeUs) {
        if (relativeUs >= Integer.MIN_VALUE && relativeUs <= Integer.MAX_VALUE) {
            return toUnixUs((int) relativeUs);
        }
        return baseUs + currentTrack.unwrapper.unwrapRaw(relativeUs);
    }

    private byte[] buildIOHeader(long dataTablePosition) {
        return buildIOHeader(dataTablePosition, snapshot);
    }

    private byte[] buildIOHeader(long dataTablePosition, RecordingConfigurationSnapshot headerSnapshot) {
        FlatBufferBuilder builder = new FlatBufferBuilder(1024);
        int info = builder.createString(Aedat4InfoNode.build(tracks, compression, recordingTimeZone,
                lossyTimeShift, lossyCollapsePolarities));
        int root = IOHeader.createIOHeader(builder, compression, dataTablePosition, info);
        builder.finishSizePrefixed(root, "IOHE");
        return builder.sizedByteArray();
    }

    private Aedat4FileDataIndex.Rows indexRows() {
        return new Aedat4FileDataIndex.Rows() {
            @Override
            public int size() {
                return dataDefinitions.size();
            }

            @Override
            public long byteOffset(int index) {
                return dataDefinitions.get(index).byteOffset;
            }

            @Override
            public int streamId(int index) {
                return dataDefinitions.get(index).streamId;
            }

            @Override
            public int payloadSize(int index) {
                return dataDefinitions.get(index).size;
            }

            @Override
            public long numElements(int index) {
                return dataDefinitions.get(index).numElements;
            }

            @Override
            public long timestampStart(int index) {
                return dataDefinitions.get(index).timestampStart;
            }

            @Override
            public long timestampEnd(int index) {
                return dataDefinitions.get(index).timestampEnd;
            }
        };
    }

    /**
     * Release the file without writing the FileDataTable. The bytes on disk are
     * not a readable AEDAT-4 file; Save As deletes them after cancel.
     */
    public synchronized void discard() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        IOException failure = null;
        try {
            outputStream.close();
        } catch (IOException e) {
            failure = e;
        }
        if (channel.isOpen()) {
            try {
                channel.close();
            } catch (IOException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        Throwable failure = null;
        try {
            flushOpenLossyBins();
            long tablePosition = Aedat4FileDataIndex.write(channel, compression, indexRows());
            byte[] patchedHeader = buildIOHeader(tablePosition);
            if (patchedHeader.length != headerBytes.length) {
                throw new IOException(String.format(
                        "AEDAT-4 IOHeader size changed on close (%d -> %d); cannot patch dataTablePosition=%d",
                        headerBytes.length, patchedHeader.length, tablePosition));
            }
            long end = channel.position();
            channel.position(headerPosition);
            channel.write(ByteBuffer.wrap(patchedHeader));
            channel.position(end);
            headerBytes = patchedHeader;
        } catch (IOException | RuntimeException e) {
            failure = e;
        } finally {
            // Finalization failures (including a mutable-chip IOHeader size change)
            // must never retain the caller-supplied file handle. Close the owning
            // stream exactly once; if a custom stream throws before closing its
            // channel, the still-open channel is the fallback cleanup layer.
            try {
                outputStream.close();
            } catch (IOException | RuntimeException closeFailure) {
                failure = appendFailure(failure, closeFailure);
            }
            if (channel.isOpen()) {
                try {
                    channel.close();
                } catch (IOException | RuntimeException closeFailure) {
                    failure = appendFailure(failure, closeFailure);
                }
            }
        }
        rethrowCloseFailure(failure);
        log.info(formatCompressionSummary());
    }

    private static Throwable appendFailure(Throwable primary, Throwable next) {
        if (primary == null) {
            return next;
        }
        if (next != primary) {
            primary.addSuppressed(next);
        }
        return primary;
    }

    private static void rethrowCloseFailure(Throwable failure) throws IOException {
        if (failure == null) {
            return;
        }
        if (failure instanceof IOException) {
            throw (IOException) failure;
        }
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        throw new IOException("Unexpected AEDAT-4 close failure", failure);
    }

    /**
     * Estimated packet-payload compression vs uncompressed FlatBuffers
     * (headers/FileDataTable excluded). Relative measure of LZ4/ZSTD gain.
     */
    public String formatCompressionSummary() {
        if (uncompressedPayloadBytes <= 0) {
            return String.format("AEDAT-4 %s: no packet payloads written",
                    Aedat4Compression.nameOf(compression));
        }
        return "AEDAT-4 " + Aedat4Compression.formatPayloadCompression(
                compression, uncompressedPayloadBytes, compressedPayloadBytes)
                + (lossyTimeShift >= 0 ? ", lossy time bins shift " + lossyTimeShift : "")
                + (lossyCollapsePolarities ? ", collapse On/Off" : "");
    }

    /** Uncompressed FlatBuffer packet payload bytes (before LZ4/ZSTD). */
    public long getUncompressedPayloadBytes() {
        return uncompressedPayloadBytes;
    }

    /** On-disk packet payload bytes after compression (same as uncompressed if NONE). */
    public long getCompressedPayloadBytes() {
        return compressedPayloadBytes;
    }

    /** {@code compressed / uncompressed} payload ratio, or 1 if nothing written. */
    public double getPayloadCompressionRatio() {
        if (uncompressedPayloadBytes <= 0) {
            return 1.0;
        }
        return compressedPayloadBytes / (double) uncompressedPayloadBytes;
    }

    @Override
    public String toString() {
        long events = 0;
        long frames = 0;
        long imuSamples = 0;
        for (DataDefinition d : dataDefinitions) {
            int rem = d.streamId % Aedat4CameraTrack.STREAMS_PER_CAMERA;
            if (rem < 0) {
                rem += Aedat4CameraTrack.STREAMS_PER_CAMERA;
            }
            if (rem == 0) {
                events += d.numElements;
            } else if (rem == 1) {
                frames += d.numElements;
            } else if (rem == 2) {
                imuSamples += d.numElements;
            }
        }
        EngineeringFormat eng = new EngineeringFormat();
        eng.setPrecision(1);
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("AEDAT-4 %s: %s events, %s frames, %s IMU samples",
                Aedat4Compression.nameOf(compression),
                eng.format((double) events).trim(),
                eng.format((double) frames).trim(),
                eng.format((double) imuSamples).trim()));
        long tMin = Long.MAX_VALUE;
        long tMax = Long.MIN_VALUE;
        // EVTS data-table times only (same span File Info uses). Copied FRME/IMU
        // used to store relative µs while rewritten EVTS store Unix µs.
        for (DataDefinition d : dataDefinitions) {
            int rem = d.streamId % Aedat4CameraTrack.STREAMS_PER_CAMERA;
            if (rem < 0) {
                rem += Aedat4CameraTrack.STREAMS_PER_CAMERA;
            }
            if (rem != 0) {
                continue;
            }
            if (d.timestampStart > 0 && d.timestampStart < tMin) {
                tMin = d.timestampStart;
            }
            if (d.timestampEnd > tMax) {
                tMax = d.timestampEnd;
            }
        }
        if (tMax > tMin && tMin != Long.MAX_VALUE) {
            sb.append(", duration=").append(formatDurationHmsUs(tMax - tMin));
        }
        if (uncompressedPayloadBytes > 0) {
            sb.append("; ").append(Aedat4Compression.formatPayloadCompression(
                    compression, uncompressedPayloadBytes, compressedPayloadBytes));
        }
        return sb.toString();
    }

    /** Compact duration from microseconds, e.g. {@code 1m37s}. */
    static String formatDurationHmsUs(long durationUs) {
        return AEViewer.formatRecordingDurationUs(durationUs);
    }

    private static long[] ensureLongs(long[] a, int n) {
        return a == null || a.length < n ? new long[n] : a;
    }

    private static short[] ensureShorts(short[] a, int n) {
        return a == null || a.length < n ? new short[n] : a;
    }

    private static boolean[] ensureBooleans(boolean[] a, int n) {
        return a == null || a.length < n ? new boolean[n] : a;
    }

    private static final class DataDefinition {
        final long byteOffset;
        final int streamId;
        final int size;
        final long numElements;
        final long timestampStart;
        final long timestampEnd;

        DataDefinition(long byteOffset, int streamId, int size, long numElements, long timestampStart, long timestampEnd) {
            this.byteOffset = byteOffset;
            this.streamId = streamId;
            this.size = size;
            this.numElements = numElements;
            this.timestampStart = timestampStart;
            this.timestampEnd = timestampEnd;
        }
    }
}
