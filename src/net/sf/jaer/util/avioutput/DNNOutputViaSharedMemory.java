/*
 * Copyright (C) 2026 Tobi Delbruck / SensorsINI.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 */
package net.sf.jaer.util.avioutput;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.awt.GraphicsEnvironment;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import net.sf.jaer.Description;
import net.sf.jaer.DevelopmentStatus;
import net.sf.jaer.Help;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.util.LocalPortOwner;
import net.sf.jaer.event.ApsDvsEvent;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.FramePacket;
import net.sf.jaer.event.PacketType;
import net.sf.jaer.event.PolarityEvent;
import net.sf.jaer.eventprocessing.EventFilter2D;
import net.sf.jaer.eventprocessing.FilterChain;

/**
 * Publishes DVS data to a memory-mapped file plus localhost TCP for a local
 * Python DNN consumer. Two payload modes share one HELLO / FRAME_READY
 * control path: 64×64 uint8 event frames (Roshambo) or packed
 * {@code (t, x, y, p)} event packets (FireNet / E2VID). DAVIS APS frames
 * are a second mmap and TCP port beside that stream. They do not replace it.
 * <p>
 * Open from File → Remote → DNN shared memory output…
 *
 * @author tobi
 */
@Description("Publishes DVS event frames, event packets, or DAVIS APS frames to mmap + localhost TCP for a Python DNN")
@Help("""
<html>
<body>
<h2>DNNOutputViaSharedMemory</h2>
<p><b>Overview for new users</b> (live camera server + reading recordings in Python):
<a href="https://github.com/SensorsINI/jaer/blob/master/docs/README-DNN-OpenCV-ROS.md">docs/README-DNN-OpenCV-ROS.md</a>.</p>
<p>Publishes DVS data to a <b>memory-mapped file</b> plus a localhost
<b>TCP JSON-lines</b> control channel so a local Python process can run a DNN.
Choose <code>outputMode</code> for the consumer:</p>
<ul>
<li><b>EventFrames</b> — 64&times;64 uint8 event-count frames for
<a href="https://github.com/SensorsINI/dextra-roshambo-python">dextra-roshambo-python</a>
(replaces <code>producer.py</code> / pyaer). A frame can close after a
constant event count, a constant duration, or an area event count.</li>
<li><b>EventPackets</b> — packed <code>(t, x, y, p)</code> packets for
<a href="https://github.com/SensorsINI/rpg_e2vid">rpg_e2vid / FireNet</a>
frame reconstruction. A packet can close after a constant event count or a
constant duration.</li>
<li><b>APS frames</b> — the DAVIS grayscale camera picture (uint16), on its own
mmap and TCP port. Not an <code>outputMode</code>. <code>publishAps</code> runs
beside whichever mode is selected. pyjaer <code>aps_frame()</code> returns
<code>pixels</code> (uint16), <code>image</code> (uint8 scaled from that frame),
and <code>timestamp_us</code>.
<code>event_frame()</code> is the event-count histogram:
<code>image</code> (uint8), <code>timestamp_start_us</code>, and
<code>timestamp_end_us</code>.</li>
</ul>
<p>Also under File → Remote → <b>DNN shared memory output…</b>.
See the <a href="https://sensors.ini.ch/research/projects/dextra">Dextra project</a>
and <a href="https://github.com/SensorsINI/jaer">jAER</a>.</p>
<hr>
<h3>EventFrames (Roshambo)</h3>
<ol>
<li>Set <code>outputMode</code> to <b>EventFrames</b>. Defaults: output
<b>64&times;64</b>, <code>dvsGrayScale=16</code>, <code>rectifyPolarities=true</code>,
<code>normalizeFrame=false</code>, <code>showOutput=true</code>, TCP port
<code>14100</code>. Use the <b>Show output</b> toggle to pop up or hide the DVS histogram window.</li>
<li>Note <code>mmapPath</code> (currently <code>{mmapPath}</code>) and
<code>controlPort</code> (currently <code>{controlPort}</code>).</li>
<li>Play a live camera, or sample throws:
<a href="https://drive.google.com/file/d/1hEI4HMODwAu6Pm9P4oDecePbfv--Lwbg/view?usp=drive_link">Davis346 Roshambo throws</a>
(chip <b>Davis346blue</b>).</li>
<li>In <code>dextra-roshambo-python</code>:
<pre>
python consumer.py --jaer-mmap {mmapPath} --serial_port None --windowed
</pre>
<code>--jaer-tcp 127.0.0.1:{controlPort}</code> is the default with
<code>--jaer-mmap</code>. Use <code>--jaer-tcp None</code> to poll mmap sequence
numbers only.</li>
</ol>
<p>Linux/macOS typical path: <code>/tmp/jaer/jaer_dvs_frames.mmap</code>.
Windows: <code>%TEMP%\\jaer\\jaer_dvs_frames.mmap</code>.</p>
<p>If the CNN image looks upside-down, toggle <code>flipY</code> so row 0 matches
the training set (OpenCV / top-left origin). Default is off (jAER lower-left).</p>
<p>Pixels are rectified event counts clipped at <code>dvsGrayScale</code> and
scaled to 0–255 (same as dextra-roshambo-python <code>producer.py</code>), not
the 3-sigma display pixmap. Every completed histogram is published.
A slow consumer misses overwritten slots. Each slot is little-endian.
The file holds 32 slots. Slot size =
64 + width&times;height bytes. Magic <code>JAER</code>, <code>channels=1</code>,
<code>dtype=U8</code>. Byte at <code>(x, y)</code> is at
<code>offset = 64 + y * width + x</code>.
Header <code>uint64</code> at offset 28 is the last event time in the window.
Header <code>uint64</code> at offset 36 is the first event time.
Both are the 32-bit jAER timestamp, zero-extended.
pyjaer <code>event_frame()</code> returns <code>image</code> (uint8),
<code>timestamp_start_us</code>, and <code>timestamp_end_us</code>.</p>
<hr>
<h3>EventPackets (FireNet / E2VID)</h3>
<ol>
<li>Set <code>outputMode</code> to <b>EventPackets</b>. Leave
<code>eventsPerWindow=0</code> to use
<code>width &times; height &times; numEventsPerPixel</code> (0.35, same as E2VID).
<code>eventWindowTimeSliceMethod</code> can be <code>EventCount</code> or
<code>TimeIntervalUs</code>. Default TCP port is <code>14101</code>.</li>
<li>Leave <code>flipY</code> checked (default on in this mode): jAER
<code>y=0</code> is lower-left; Python / OpenCV / FireNet use upper-left, so
exported <code>y</code> is <code>height-1-y</code>.</li>
<li>In <code>rpg_e2vid</code>:
<pre>
uv run python live_reconstruction.py -c pretrained/E2VID_lightweight.pth.tar --auto_hdr --display --show_events
</pre>
Default TCP is <code>127.0.0.1:{controlPort}</code>.</li>
</ol>
<p>Default path: <code>%TEMP%\\jaer\\jaer_dvs_events.mmap</code> (Windows) or
<code>/tmp/jaer/jaer_dvs_events.mmap</code>.</p>
<p>Double-buffered mmap: two slots of 64-byte header plus
<code>maxEvents &times; 16</code> bytes. Magic <code>JAER</code>,
<code>dtype=EVENT</code> (2). Event record (little-endian, 16 bytes):
<code>int64 t_us</code>, <code>uint16 x</code>, <code>uint16 y</code>,
<code>uint8 p</code> (0=Off, 1=On), 3 pad bytes.
<code>t_us</code> is the 32-bit jAER timestamp zero-extended.
<code>seq</code> is written last (publication fence).</p>
<hr>
<h3>APS frames (DAVIS grayscale)</h3>
<ol>
<li>Check <b>publishAps</b>. This does not change <code>outputMode</code>, so
EventPackets or EventFrames keeps its own file and port.</li>
<li>Remote command <code>sharedmemory aps on</code> (and <code>sharedmemory aps off</code>).
<code>sharedmemory status</code> reports the current publisher. Trailing
<code>session</code> changes this run without writing preferences.
pyjaer <code>jaer.aps_frame()</code> sends <code>aps on session</code> on the first call
and restores the previous state on <code>close()</code>.
<code>sharedmemory off</code> stops APS as well as the DVS publisher.</li>
<li>Path <code>{apsMmapPath}</code>, TCP <code>127.0.0.1:{apsControlPort}</code>.
Defaults: <code>jaer_aps_frames.mmap</code> under <code>%TEMP%\\jaer</code> or
<code>/tmp/jaer</code>, port <code>14102</code>.</li>
<li>Play a DAVIS with APS on, or a recording that contains frames (DAVIS346, DAVIS240C).
Color frames are skipped.</li>
</ol>
<p>Each slot is little-endian. Slot size = 64 + width&times;height&times;2 bytes.
Two slots. Magic <code>JAER</code>, <code>channels=1</code>, <code>dtype=U16</code> (3).
The uint16 at <code>(x, y)</code> is at
<code>offset = 64 + (y * width + x) * 2</code>, as stored in the
<code>FramePacket</code> (not rescaled). The header timestamp is the frame end
time in microseconds. <code>seq</code> is written last.
<code>apsFlipY</code> defaults off, so row 0 is jAER's bottom row.
pyjaer <code>aps_frame()</code> returns <code>pixels</code> (uint16,
<code>(height, width)</code>), <code>image</code> (uint8, same shape, scaled
from that frame's min and max), and <code>timestamp_us</code> (frame end).
<code>event_frame()</code> is the event-count histogram
(<code>image</code> uint8, plus start and end timestamps), not this picture.</p>
<hr>
<h3>Protocol (shared)</h3>
<p>Remote commands and saved preferences still accept the former names
<code>EventWindows</code> and <code>EventCountFrames</code>.</p>
<p>EventFrames and EventPackets share one mmap and one localhost
<b>TCP control channel</b>. EventFrames uses a 32-slot ring so every
histogram is published. EventPackets and APS stay double-buffered. APS frames
use a second file and a second port. Both speak JSON lines on
<code>127.0.0.1</code>: <code>HELLO</code> on connect, one <code>FRAME_READY</code>
per published frame. The consumer reads the next unread <code>seq</code> as
quickly as it can. The APS <code>FRAME_READY</code> sets <code>dtype</code> to
<code>U16</code>.</p>
<p>jAER does not load TensorFlow or PyTorch; CNN weights stay in the Python project.</p>
</body>
</html>
""")
@DevelopmentStatus(DevelopmentStatus.Status.Experimental)
public class DNNOutputViaSharedMemory extends DvsFramerSingleFrame {

    public static final int PROTOCOL_VERSION = 1;
    // Optional source ID in formerly reserved header bytes (protocol v1).
    private static final short HAS_FILE_SOURCE_ID = 1;
    private static final int FILE_SOURCE_ID_OFFSET = 48;
    public static final int HEADER_BYTES = 64;
    public static final int NUM_BUFFERS = 2;
    /**
     * Event-count frames use a deeper ring so every histogram from one AEViewer
     * packet can sit in shared memory until the consumer reads it. A slow
     * consumer still drops the oldest slots; offline replay comes later.
     */
    public static final int NUM_BUFFERS_FRAMES = 32;
    private static final int NOTIFY_QUEUE_LIMIT = 256;
    public static final int EVENT_BYTES = 16;
    public static final int DTYPE_U8 = 1;
    public static final int DTYPE_EVENT = 2;
    /** Little-endian uint16 grayscale APS pixels. Not an {@link OutputMode}. */
    public static final int DTYPE_U16 = 3;
    public static final int DEFAULT_CONTROL_PORT_FRAMES = 14100;
    public static final int DEFAULT_CONTROL_PORT_EVENTS = 14101;
    public static final int DEFAULT_CONTROL_PORT_APS = 14102;
    public static final int DEFAULT_MAX_EVENTS = 100000;
    public static final byte[] MAGIC = new byte[]{'J', 'A', 'E', 'R'};

    /** Ports this process is listening on, so a failed bind can name the chip. */
    private static final ConcurrentHashMap<Integer, String> BOUND_PORTS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Long> LAST_PORT_WARNING_MS = new ConcurrentHashMap<>();
    private static final long PORT_WARNING_GAP_MS = 15_000L;

    public static final String GROUP_OUTPUT = "1. Output";
    public static final String GROUP_EVENTS = "2. Event packets (e.g. FireNet)";
    public static final String GROUP_FRAMES = "3. Event frames (e.g. Roshambo)";
    public static final String GROUP_CROPPING = "4. Cropping";
    public static final String GROUP_APS = "5. APS frames";

    /**
     * Payload written to each mmap slot.
     */
    public enum OutputMode {
        EventFrames,
        EventPackets
    }

    /**
     * How EventPackets slices are closed (independent of DvsFramer frame slicing).
     */
    public enum EventWindowTimeSliceMethod {
        EventCount,
        TimeIntervalUs
    }

    private OutputMode outputMode = restoredOutputMode();
    private String mmapPath;
    private int controlPort;
    private boolean flipY;
    private boolean deleteMmapOnCleanup = getBoolean("deleteMmapOnCleanup", true);

    private int eventsPerWindow = getInt("eventsPerWindow", 0);
    private float numEventsPerPixel = getFloat("numEventsPerPixel", 0.35f);
    private EventWindowTimeSliceMethod eventWindowTimeSliceMethod = EventWindowTimeSliceMethod.valueOf(
            getString("eventWindowTimeSliceMethod", EventWindowTimeSliceMethod.EventCount.name()));
    private int eventWindowDurationUs = getInt("eventWindowDurationUs", 33000);
    private int maxEvents = getInt("maxEvents", DEFAULT_MAX_EVENTS);

    private boolean publishAps = getBoolean("publishAps", false);
    private String apsMmapPath = getString("apsMmapPath", defaultApsMmapPath());
    private int apsControlPort = getInt("apsControlPort", DEFAULT_CONTROL_PORT_APS);
    private boolean apsFlipY = getBoolean("apsFlipY", false);
    private boolean loggedColorSkip;

    private RandomAccessFile mmapFile;
    private FileChannel mmapChannel;
    private MappedByteBuffer mapped;
    private int mappedWidth;
    private int mappedHeight;
    private int mappedMaxEvents;
    private int nextSeq = 1;

    private long[] windowTUs;
    private int[] windowX;
    private int[] windowY;
    private byte[] windowP;
    private int eventCount;
    private long firstTimestampUs;
    private long lastTimestampUs;
    private long eventFileSourceId;
    private boolean windowStarted;

    private ServerSocket serverSocket;
    private Thread acceptThread;
    private Thread notifyThread;
    private final CopyOnWriteArrayList<Socket> clients = new CopyOnWriteArrayList<>();
    private long lastClientLogMs;
    private int suppressedClientLogs;
    private final AtomicBoolean publisherRunning = new AtomicBoolean(false);
    private final ConcurrentLinkedQueue<String> pendingNotify = new ConcurrentLinkedQueue<>();
    private final Object notifyLock = new Object();
    private volatile String lastError;

    private RandomAccessFile apsMmapFile;
    private FileChannel apsMmapChannel;
    private MappedByteBuffer apsMapped;
    private int apsMappedWidth;
    private int apsMappedHeight;
    private int apsNextSeq = 1;
    /** Last APS start/end pair written to the mmap. Overlapping slices reuse that pair. */
    private boolean havePublishedApsFrame;
    private long lastPublishedApsStartUs;
    private long lastPublishedApsEndUs;
    private ServerSocket apsServerSocket;
    private Thread apsAcceptThread;
    private Thread apsNotifyThread;
    private final CopyOnWriteArrayList<Socket> apsClients = new CopyOnWriteArrayList<>();
    private long lastApsClientLogMs;
    private int suppressedApsClientLogs;
    private final AtomicBoolean apsPublisherRunning = new AtomicBoolean(false);
    private final ConcurrentLinkedQueue<String> apsPendingNotify = new ConcurrentLinkedQueue<>();
    private final Object apsNotifyLock = new Object();

    public DNNOutputViaSharedMemory(AEChip chip) {
        super(chip);
        setRemoteIo(true);
        loadSettingsForMode();
        setDvsGrayScale(getInt("dvsGrayScale", 16));
        setNormalizeFrame(getBoolean("normalizeFrame", false));
        hideProperty("showFrames");
        hideProperty("showOutput");
        setShowOutput(getBoolean("showOutput", getBoolean("showFrames", true)));
        setGroupTooltip(GROUP_EVENTS,
                "Packed (t,x,y,p) packets for FireNet / E2VID. A packet closes after a constant event count or a constant duration.");
        setGroupTooltip(GROUP_FRAMES,
                "Uint8 event-count frames for Roshambo. A frame closes after a constant event count, a constant duration, or an area event count.");
        setPropertyTooltipBold(GROUP_OUTPUT, "outputMode",
                "EventFrames: 64x64 uint8 frames (Roshambo). EventPackets: packed (t,x,y,p) (FireNet / E2VID)");
        setPropertyTooltip(GROUP_OUTPUT, "mmapPath", "memory-mapped file path shared with the Python consumer");
        setPropertyTooltip(GROUP_OUTPUT, "controlPort", "localhost TCP port for JSON-lines HELLO / FRAME_READY (127.0.0.1 only)");
        setPropertyTooltip(GROUP_OUTPUT, "flipY",
                "EventFrames: write row 0 as sensor y=height-1 (OpenCV). EventPackets: export y with 0 at the top (default on)");
        setPropertyTooltip(GROUP_OUTPUT, "deleteMmapOnCleanup", "delete the mmap file when the filter is disabled or jAER exits");
        setPropertyTooltip(GROUP_FRAMES, "outputImageWidth",
                "histogram width, at most the sensor width (Roshambo default 64)");
        setPropertyTooltip(GROUP_FRAMES, "outputImageHeight",
                "histogram height, at most the sensor height (Roshambo default 64)");
        setPropertyTooltip(GROUP_FRAMES, "dvsGrayScale", "full-scale event count; pixels scaled to 0-255");
        setPropertyTooltip(GROUP_FRAMES, "dvsEventsPerFrame", "events accumulated per histogram frame");
        setPropertyTooltip(GROUP_FRAMES, "timeSliceMethod", "close a frame after N events, after timeDurationUsPerFrame, or after an area event count");
        setPropertyTooltip(GROUP_FRAMES, "timeDurationUsPerFrame", "frame duration when timeSliceMethod is TimeIntervalUs");
        setPropertyTooltip(GROUP_FRAMES, "rectifyPolarities", "ignore ON/OFF sign (Roshambo default on)");
        setPropertyTooltip(GROUP_FRAMES, "normalizeFrame", "3-sigma normalize (Roshambo default off)");
        setPropertyTooltip(GROUP_FRAMES, "showOutput",
                "Show or hide the EventFrames DVS histogram window. EventPackets has no DVS frame preview");
        setPropertyTooltip(GROUP_FRAMES, "renderAllDvsFrames",
                "Play every completed DVS histogram in the preview window. Single-step then shows a short video of that packet. Off (default) draws only the last frame");
        setPropertyTooltip(GROUP_CROPPING, "frameCutTop", "pixels to cut from the top of the original image before downsampling");
        setPropertyTooltip(GROUP_CROPPING, "frameCutBottom", "pixels to cut from the bottom of the original image before downsampling");
        setPropertyTooltip(GROUP_CROPPING, "frameCutLeft", "pixels to cut from the left of the original image before downsampling");
        setPropertyTooltip(GROUP_CROPPING, "frameCutRight", "pixels to cut from the right of the original image before downsampling");
        setPropertyTooltip(GROUP_EVENTS, "eventsPerWindow", "events per packet when EventCount; 0 = width*height*numEventsPerPixel");
        setPropertyTooltip(GROUP_EVENTS, "numEventsPerPixel", "used when eventsPerWindow=0 (E2VID default 0.35)");
        setPropertyTooltip(GROUP_EVENTS, "eventWindowTimeSliceMethod", "close a packet after N events or after eventWindowDurationUs");
        setPropertyTooltip(GROUP_EVENTS, "eventWindowDurationUs", "packet duration in microseconds when TimeIntervalUs");
        setPropertyTooltip(GROUP_EVENTS, "maxEvents", "mmap slot capacity (must be >= events per packet)");
        setPropertyTooltip(GROUP_APS, "publishAps",
                "Publish each grayscale DAVIS frame on its own mmap and TCP port. Does not change outputMode");
        setPropertyTooltip(GROUP_APS, "apsMmapPath", "mmap file for uint16 APS frames");
        setPropertyTooltip(GROUP_APS, "apsControlPort", "localhost TCP port for APS HELLO / FRAME_READY (127.0.0.1)");
        setPropertyTooltip(GROUP_APS, "apsFlipY",
                "Write APS row 0 as sensor y=height-1. Default off: pixels as captured");
        if (chip != null && chip.getSizeX() > 0) {
            setOutputImageWidth(getOutputImageWidth());
        }
        if (chip != null && chip.getSizeY() > 0) {
            setOutputImageHeight(getOutputImageHeight());
        }
        ensureWindowCapacity(maxEvents);
    }

    @Override
    public String getHelp() {
        String html = super.getHelp();
        if (html == null) {
            return null;
        }
        String path = mmapPath != null ? mmapPath : defaultMmapPath(outputMode);
        String apsPath = apsMmapPath != null ? apsMmapPath : defaultApsMmapPath();
        return html.replace("{mmapPath}", path)
                .replace("{controlPort}", Integer.toString(controlPort))
                .replace("{apsMmapPath}", apsPath)
                .replace("{apsControlPort}", Integer.toString(apsControlPort));
    }

    public static DNNOutputViaSharedMemory find(AEChip chip) {
        if (chip == null || chip.getFilterChain() == null) {
            return null;
        }
        return (DNNOutputViaSharedMemory) chip.getFilterChain().findFilter(DNNOutputViaSharedMemory.class);
    }

    /**
     * Appends a disabled sender if the saved filter chain does not include it.
     */
    public static void ensurePresent(AEChip chip) {
        if (chip == null) {
            return;
        }
        FilterChain chain = chip.getFilterChain();
        if (chain == null || chain.findFilter(DNNOutputViaSharedMemory.class) != null) {
            return;
        }
        try {
            DNNOutputViaSharedMemory f = new DNNOutputViaSharedMemory(chip);
            chain.add(f);
            f.initFilter();
            f.setPreferredEnabledState();
            ArrayList<String> names = new ArrayList<>();
            for (EventFilter2D x : chain) {
                names.add(x.getClass().getName());
            }
            chain.storePreferredFiltersForChip(names);
            log.info("Appended DNNOutputViaSharedMemory to filter chain for " + chip.getClass().getSimpleName());
        } catch (Exception e) {
            log.log(Level.WARNING, "Could not add DNNOutputViaSharedMemory: " + e, e);
        }
    }

    /**
     * Maps pre-merge sender class names to this combined filter.
     */
    public static String remapLegacyClassName(String className) {
        if (className == null) {
            return null;
        }
        if (className.equals("net.sf.jaer.util.avioutput.SharedMemoryDVSFrameSender")
                || className.equals("net.sf.jaer.util.avioutput.SharedMemoryEventWindowSender")) {
            return DNNOutputViaSharedMemory.class.getName();
        }
        return className;
    }

    /**
     * Parses {@code EventPackets} or {@code EventFrames}.
     * Accepts the former names {@code EventWindows} and {@code EventCountFrames}.
     *
     * @return the mode, or null if the name is unknown
     */
    public static OutputMode parseOutputMode(String name) {
        if (name == null) {
            return null;
        }
        String n = name.trim();
        if (n.equalsIgnoreCase(OutputMode.EventPackets.name())
                || n.equalsIgnoreCase("EventWindows")) {
            return OutputMode.EventPackets;
        }
        if (n.equalsIgnoreCase(OutputMode.EventFrames.name())
                || n.equalsIgnoreCase("EventCountFrames")) {
            return OutputMode.EventFrames;
        }
        return null;
    }

    private static String legacyOutputModeName(OutputMode mode) {
        return mode == OutputMode.EventPackets ? "EventWindows" : "EventCountFrames";
    }

    private OutputMode restoredOutputMode() {
        String saved = getString("outputMode", OutputMode.EventFrames.name());
        OutputMode parsed = parseOutputMode(saved);
        if (parsed == null) {
            log.warning("Unknown DNN outputMode " + saved + "; using EventFrames");
            parsed = OutputMode.EventFrames;
        }
        if (!parsed.name().equals(saved)) {
            putString("outputMode", parsed.name());
        }
        return parsed;
    }

    public static String defaultMmapPath(OutputMode mode) {
        String name = mode == OutputMode.EventPackets ? "jaer_dvs_events.mmap" : "jaer_dvs_frames.mmap";
        return new File(net.sf.jaer.util.JaerTmpdir.get(), name).getAbsolutePath();
    }

    public static int defaultControlPort(OutputMode mode) {
        return mode == OutputMode.EventPackets ? DEFAULT_CONTROL_PORT_EVENTS : DEFAULT_CONTROL_PORT_FRAMES;
    }

    public static String defaultApsMmapPath() {
        return new File(net.sf.jaer.util.JaerTmpdir.get(), "jaer_aps_frames.mmap").getAbsolutePath();
    }

    public static boolean defaultFlipY(OutputMode mode) {
        return mode == OutputMode.EventPackets;
    }

    public static int slotSizeU8(int width, int height) {
        return HEADER_BYTES + Math.max(0, width) * Math.max(0, height);
    }

    public static int fileSizeU8(int width, int height) {
        return NUM_BUFFERS_FRAMES * slotSizeU8(width, height);
    }

    public static int slotSizeEvents(int maxEvents) {
        return HEADER_BYTES + Math.max(0, maxEvents) * EVENT_BYTES;
    }

    public static int fileSizeEvents(int maxEvents) {
        return NUM_BUFFERS * slotSizeEvents(maxEvents);
    }

    public static int slotSizeU16(int width, int height) {
        return HEADER_BYTES + Math.max(0, width) * Math.max(0, height) * 2;
    }

    public static int fileSizeU16(int width, int height) {
        return NUM_BUFFERS * slotSizeU16(width, height);
    }

    private String mmapPathKey() {
        return "mmapPath." + outputMode.name();
    }

    private String controlPortKey() {
        return "controlPort." + outputMode.name();
    }

    private String flipYKey() {
        return "flipY." + outputMode.name();
    }

    private void loadSettingsForMode() {
        String legacy = legacyOutputModeName(outputMode);
        String pathKey = mmapPathKey();
        String portKey = controlPortKey();
        String flipKey = flipYKey();
        if (!isPreferenceStored(pathKey) && isPreferenceStored("mmapPath." + legacy)) {
            mmapPath = getString("mmapPath." + legacy, defaultMmapPath(outputMode));
            putString(pathKey, mmapPath);
        } else {
            mmapPath = getString(pathKey, defaultMmapPath(outputMode));
        }
        if (!isPreferenceStored(portKey) && isPreferenceStored("controlPort." + legacy)) {
            controlPort = getInt("controlPort." + legacy, defaultControlPort(outputMode));
            putInt(portKey, controlPort);
        } else {
            controlPort = getInt(portKey, defaultControlPort(outputMode));
        }
        if (!isPreferenceStored(flipKey) && isPreferenceStored("flipY." + legacy)) {
            flipY = getBoolean("flipY." + legacy, defaultFlipY(outputMode));
            putBoolean(flipKey, flipY);
        } else {
            flipY = getBoolean(flipKey, defaultFlipY(outputMode));
        }
    }

    private int chipWidth() {
        return chip != null ? Math.max(1, chip.getSizeX()) : 1;
    }

    private int chipHeight() {
        return chip != null ? Math.max(1, chip.getSizeY()) : 1;
    }

    /** Width/height for the event-count frame. At least 1, and at most the sensor size when that size is known. */
    private int clipOutputDim(int value, int sensorSize) {
        if (value < 1) {
            value = 1;
        }
        if (sensorSize > 0 && value > sensorSize) {
            return sensorSize;
        }
        return value;
    }

    int targetEventsPerWindow() {
        if (eventsPerWindow > 0) {
            return eventsPerWindow;
        }
        return Math.max(1, Math.round(chipWidth() * chipHeight() * numEventsPerPixel));
    }

    private void ensureWindowCapacity(int n) {
        if (n < 1) {
            n = 1;
        }
        if (windowTUs != null && windowTUs.length >= n) {
            return;
        }
        windowTUs = new long[n];
        windowX = new int[n];
        windowY = new int[n];
        windowP = new byte[n];
    }

    @Override
    public void initFilter() {
        super.initFilter();
        resetEventWindow();
        if (isFilterEnabled()) {
            startPublisher();
            if (publishAps) {
                startApsPublisher();
            }
        }
    }

    @Override
    public void resetFilter() {
        super.resetFilter();
        resetEventWindow();
    }

    private void resetEventWindow() {
        eventCount = 0;
        windowStarted = false;
        firstTimestampUs = 0;
        lastTimestampUs = 0;
    }

    @Override
    synchronized public void setFilterEnabled(boolean yes) {
        super.setFilterEnabled(yes);
        applyPublisherForEnabled(yes);
    }

    @Override
    synchronized public void setFilterEnabledSession(boolean yes) {
        super.setFilterEnabledSession(yes);
        applyPublisherForEnabled(yes);
    }

    private void applyPublisherForEnabled(boolean yes) {
        if (yes) {
            startPublisher();
            if (publishAps) {
                startApsPublisher();
            }
            applyShowFramesWindow();
        } else {
            stopPublisher();
            stopApsPublisher();
        }
    }

    @Override
    synchronized public void cleanup() {
        // AEChip.cleanup() calls this on every chip switch. Close TCP first so
        // the next chip can bind 14100/14101/14102, then dispose the preview.
        stopPublisher();
        stopApsPublisher();
        super.cleanup();
    }

    @Override
    public boolean accepts(PacketType type) {
        if (type == PacketType.FRAME) {
            return publishAps;
        }
        return super.accepts(type);
    }

    @Override
    public synchronized FramePacket processFrame(FramePacket in) {
        if (!publishAps || !isFilterEnabled() || in == null || in.getSize() < 1 || in.getPixels() == null) {
            return in;
        }
        if (in.getColorMode() != FramePacket.ColorMode.GRAYSCALE) {
            if (!loggedColorSkip) {
                loggedColorSkip = true;
                log.info("APS shared memory skips " + in.getColorMode() + " frames; grayscale only");
            }
            return in;
        }
        publishApsFrame(in);
        return in;
    }

    @Override
    synchronized public void setOutputImageWidth(int width) {
        int sensor = chip != null ? chip.getSizeX() : 0;
        super.setOutputImageWidth(clipOutputDim(width, sensor));
        if (outputMode == OutputMode.EventFrames && publisherRunning.get()) {
            remapU8(getOutputImageWidth(), getOutputImageHeight());
        }
    }

    @Override
    synchronized public void setOutputImageHeight(int height) {
        int sensor = chip != null ? chip.getSizeY() : 0;
        super.setOutputImageHeight(clipOutputDim(height, sensor));
        if (outputMode == OutputMode.EventFrames && publisherRunning.get()) {
            remapU8(getOutputImageWidth(), getOutputImageHeight());
        }
    }

    public int getMinOutputImageWidth() {
        return 1;
    }

    public int getMaxOutputImageWidth() {
        int sx = chip != null ? chip.getSizeX() : 0;
        return sx > 0 ? sx : Math.max(1, getOutputImageWidth());
    }

    public int getMinOutputImageHeight() {
        return 1;
    }

    public int getMaxOutputImageHeight() {
        int sy = chip != null ? chip.getSizeY() : 0;
        return sy > 0 ? sy : Math.max(1, getOutputImageHeight());
    }

    @Override
    synchronized public EventPacket<? extends BasicEvent> filterPacket(EventPacket<? extends BasicEvent> in) {
        if (!isFilterEnabled() || in == null) {
            return in;
        }
        if (!publisherRunning.get() || mapped == null) {
            startPublisher();
        }
        if (!publisherRunning.get()) {
            return in;
        }
        if (outputMode == OutputMode.EventFrames) {
            return super.filterPacket(in);
        }
        return filterEventWindows(in);
    }

    @Override
    protected void processDvsFrame(DvsFrame frame) {
        if (outputMode != OutputMode.EventFrames) {
            return;
        }
        publishU8Frame(frame);
    }

    private EventPacket<? extends BasicEvent> filterEventWindows(EventPacket<? extends BasicEvent> in) {
        long sourceId = fileSourceId();
        if (sourceId != eventFileSourceId) {
            resetEventWindow();  // A partial window from the old file must never cross the boundary.
            eventFileSourceId = sourceId;
        }
        int width = chipWidth();
        int height = chipHeight();
        int target = targetEventsPerWindow();
        int cap = Math.max(maxEvents, target);
        if (mapped == null || mappedWidth != width || mappedHeight != height || mappedMaxEvents < cap) {
            maxEvents = cap;
            remapEvents(width, height, cap);
        }
        ensureWindowCapacity(mappedMaxEvents);
        for (BasicEvent e : in) {
            if (e.isSpecial() || e.isFilteredOut()) {
                continue;
            }
            if (!(e instanceof PolarityEvent)) {
                continue;
            }
            if (e instanceof ApsDvsEvent && !((ApsDvsEvent) e).isDVSEvent()) {
                continue;
            }
            PolarityEvent pe = (PolarityEvent) e;
            int x = pe.x;
            int y = pe.y;
            if (x < 0 || y < 0 || x >= width || y >= height) {
                continue;
            }
            if (flipY) {
                y = height - 1 - y;
            }
            long tUs = pe.timestamp & 0xffffffffL;
            byte p = (byte) (pe.polarity == PolarityEvent.Polarity.On ? 1 : 0);
            if (!windowStarted) {
                windowStarted = true;
                firstTimestampUs = tUs;
            }
            lastTimestampUs = tUs;
            if (eventCount >= mappedMaxEvents) {
                publishEventWindow(width, height);
            }
            windowTUs[eventCount] = tUs;
            windowX[eventCount] = x;
            windowY[eventCount] = y;
            windowP[eventCount] = p;
            eventCount++;
            if (eventWindowComplete(target, tUs)) {
                publishEventWindow(width, height);
            }
        }
        return in;
    }

    private boolean eventWindowComplete(int target, long tUs) {
        if (!windowStarted || eventCount < 1) {
            return false;
        }
        if (eventWindowTimeSliceMethod == EventWindowTimeSliceMethod.TimeIntervalUs) {
            long dt = tUs - firstTimestampUs;
            if (dt < 0) {
                dt += 0x100000000L;
            }
            return dt >= eventWindowDurationUs;
        }
        return eventCount >= target;
    }

    synchronized void startPublisher() {
        if (publisherRunning.get() && mapped != null) {
            return;
        }
        if (publisherRunning.get()) {
            publisherRunning.set(false);
            stopControlServer();
            unmap(false);
        }
        if (skipPreviewPublish()) {
            return;
        }
        try {
            // Bind before mapping. A failed bind must not rewrite or delete the
            // mmap file that the process already holding the port is using.
            startControlServer();
            if (outputMode == OutputMode.EventPackets) {
                int target = targetEventsPerWindow();
                int cap = Math.max(maxEvents, target);
                maxEvents = cap;
                ensureWindowCapacity(cap);
                remapEvents(chipWidth(), chipHeight(), cap);
            } else {
                remapU8(getOutputImageWidth(), getOutputImageHeight());
            }
            if (mapped == null) {
                stopControlServer();
                lastError = "could not map " + mmapPath;
                return;
            }
            publisherRunning.set(true);
            lastError = null;
            if (outputMode == OutputMode.EventPackets) {
                log.info(String.format("DNNOutputViaSharedMemory EventPackets mmap=%s  TCP=127.0.0.1:%d  %dx%d  maxEvents=%d  N=%d",
                        mmapPath, controlPort, chipWidth(), chipHeight(), mappedMaxEvents, targetEventsPerWindow()));
            } else {
                log.info(String.format("DNNOutputViaSharedMemory EventFrames mmap=%s  TCP=127.0.0.1:%d  %dx%d",
                        mmapPath, controlPort, getOutputImageWidth(), getOutputImageHeight()));
            }
        } catch (IOException e) {
            stopControlServer();
            unmap(false);
            notePortBindFailure("DNN shared memory", controlPort, e);
        }
    }

    synchronized void stopPublisher() {
        publisherRunning.set(false);
        pendingNotify.clear();
        stopControlServer();
        unmap(deleteMmapOnCleanup);
        resetEventWindow();
    }

    private void remapU8(int width, int height) {
        if (width <= 0 || height <= 0) {
            return;
        }
        if (mapped != null && mappedWidth == width && mappedHeight == height && mappedMaxEvents == 0) {
            return;
        }
        unmap(false);
        mapFile(fileSizeU8(width, height), width, height, 0);
        writeEmptyU8Headers();
        if (mapped != null) {
            log.info(String.format("mapped %s (%d bytes, %d x %dx%d uint8)",
                    mmapPath, fileSizeU8(width, height), NUM_BUFFERS_FRAMES, width, height));
        }
    }

    private void remapEvents(int width, int height, int maxEv) {
        if (width <= 0 || height <= 0 || maxEv <= 0) {
            return;
        }
        if (mapped != null && mappedWidth == width && mappedHeight == height && mappedMaxEvents >= maxEv) {
            return;
        }
        unmap(false);
        mapFile(fileSizeEvents(maxEv), width, height, maxEv);
        writeEmptyEventHeaders();
        if (mapped != null) {
            log.info(String.format("mapped %s (%d bytes, 2 x %d events, %dx%d)",
                    mmapPath, fileSizeEvents(mappedMaxEvents), mappedMaxEvents, width, height));
        }
    }

    private void mapFile(long size, int width, int height, int maxEv) {
        try {
            File f = new File(mmapPath);
            File parent = f.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            mmapFile = new RandomAccessFile(f, "rw");
            long mapSize = size;
            int mapMaxEv = maxEv;
            try {
                if (mmapFile.length() != size) {
                    mmapFile.setLength(size);
                }
            } catch (IOException resizeFailed) {
                // Windows refuses setLength while any mapping of this file is
                // still open. Keep a larger existing EventPackets file rather
                // than dropping the publisher.
                long existing = mmapFile.length();
                int existingMax = maxEventsForFileSize(existing);
                if (maxEv > 0 && existingMax >= maxEv) {
                    mapSize = existing;
                    mapMaxEv = existingMax;
                    log.fine("keeping existing " + mmapPath + " (" + existing
                            + " bytes) after resize failed: " + resizeFailed);
                } else {
                    throw resizeFailed;
                }
            }
            mmapChannel = mmapFile.getChannel();
            mapped = mmapChannel.map(FileChannel.MapMode.READ_WRITE, 0, mapSize);
            mapped.order(ByteOrder.LITTLE_ENDIAN);
            mappedWidth = width;
            mappedHeight = height;
            mappedMaxEvents = mapMaxEv;
        } catch (IOException e) {
            log.warning("could not map " + mmapPath + ": " + e);
            unmap(false);
        }
    }

    private static int maxEventsForFileSize(long size) {
        if (size < (long) NUM_BUFFERS * HEADER_BYTES || size % NUM_BUFFERS != 0) {
            return 0;
        }
        long slot = size / NUM_BUFFERS;
        long payload = slot - HEADER_BYTES;
        if (payload < EVENT_BYTES || payload % EVENT_BYTES != 0) {
            return 0;
        }
        long maxEv = payload / EVENT_BYTES;
        return maxEv > Integer.MAX_VALUE ? 0 : (int) maxEv;
    }

    /**
     * Windows keeps the file locked until the MappedByteBuffer cleaner runs.
     * Closing the channel alone leaves "user-mapped section open" on the next
     * setLength.
     */
    private static void closeMappedBuffer(ByteBuffer buffer) {
        if (buffer == null || !buffer.isDirect()) {
            return;
        }
        boolean isOldJDK = System.getProperty("java.specification.version", "99").startsWith("1.");
        try {
            if (isOldJDK) {
                Method cleaner = buffer.getClass().getMethod("cleaner");
                cleaner.setAccessible(true);
                Method clean = Class.forName("sun.misc.Cleaner").getMethod("clean");
                clean.setAccessible(true);
                clean.invoke(cleaner.invoke(buffer));
            } else {
                Class<?> unsafeClass;
                try {
                    unsafeClass = Class.forName("sun.misc.Unsafe");
                } catch (Exception ex) {
                    unsafeClass = Class.forName("jdk.internal.misc.Unsafe");
                }
                Method clean = unsafeClass.getMethod("invokeCleaner", ByteBuffer.class);
                clean.setAccessible(true);
                Field theUnsafeField = unsafeClass.getDeclaredField("theUnsafe");
                theUnsafeField.setAccessible(true);
                Object theUnsafe = theUnsafeField.get(null);
                clean.invoke(theUnsafe, buffer);
            }
        } catch (Exception ex) {
            // Best effort. A later GC may still release the mapping.
        }
    }

    private void writeEmptyU8Headers() {
        if (mapped == null) {
            return;
        }
        for (int slot = 0; slot < NUM_BUFFERS_FRAMES; slot++) {
            writeU8Header(slot, 0, mappedWidth, mappedHeight, 0, 0);
        }
        mapped.force();
    }

    private void writeEmptyEventHeaders() {
        if (mapped == null) {
            return;
        }
        for (int slot = 0; slot < NUM_BUFFERS; slot++) {
            writeEventHeader(slot, 0, mappedWidth, mappedHeight, 0, 0);
        }
        mapped.force();
    }

    private void unmap(boolean deleteFile) {
        closeMappedBuffer(mapped);
        mapped = null;
        mappedWidth = 0;
        mappedHeight = 0;
        mappedMaxEvents = 0;
        if (mmapChannel != null) {
            try {
                mmapChannel.close();
            } catch (IOException e) {
                log.fine("closing mmap channel: " + e);
            }
            mmapChannel = null;
        }
        if (mmapFile != null) {
            try {
                mmapFile.close();
            } catch (IOException e) {
                log.fine("closing mmap file: " + e);
            }
            mmapFile = null;
        }
        if (deleteFile && mmapPath != null) {
            File f = new File(mmapPath);
            if (f.exists() && !f.delete()) {
                log.fine("could not delete mmap file " + mmapPath + " (still mapped by another process?)");
            }
        }
    }

    private void publishU8Frame(DvsFrame frame) {
        if (!publisherRunning.get()) {
            return;
        }
        int width = frame.getWidth();
        int height = frame.getHeight();
        int[] eventSum = frame.getEventSum();
        if (eventSum == null || width <= 0 || height <= 0) {
            return;
        }
        if (mapped == null || mappedWidth != width || mappedHeight != height || mappedMaxEvents != 0) {
            remapU8(width, height);
        }
        if (mapped == null) {
            return;
        }
        int seq = nextSeq++;
        int slot = seq % NUM_BUFFERS_FRAMES;
        int gray = Math.max(1, getDvsGrayScale());
        int n = width * height;
        int pixelBase = slot * slotSizeU8(width, height) + HEADER_BYTES;
        for (int i = 0; i < n; i++) {
            int x = i % width;
            int y = i / width;
            int srcY = flipY ? (height - 1 - y) : y;
            int src = x + width * srcY;
            int count = eventSum[src];
            if (count < 0) {
                count = -count;
            }
            if (count > gray) {
                count = gray;
            }
            int u8 = (count * 255) / gray;
            mapped.put(pixelBase + i, (byte) u8);
        }
        long startUs = frame.getFirstTimestampUs() & 0xffffffffL;
        long endUs = frame.getLastTimestampUs() & 0xffffffffL;
        writeU8Header(slot, seq, width, height, startUs, endUs);
        mapped.force();
        String json = String.format(
                "{\"type\":\"FRAME_READY\",\"seq\":%d,\"width\":%d,\"height\":%d,\"channels\":1,\"dtype\":\"U8\",\"buffer_index\":%d,\"timestamp_us\":%d,\"timestamp_start_us\":%d,\"stride_bytes\":%d}",
                seq, width, height, slot, endUs, startUs, width);
        queueNotify(json);
    }

    private void publishEventWindow(int width, int height) {
        if (!publisherRunning.get() || eventCount < 1 || mapped == null) {
            resetEventWindow();
            return;
        }
        int n = eventCount;
        int slot = (nextSeq & 1);
        int seq = nextSeq++;
        int eventBase = slot * slotSizeEvents(mappedMaxEvents) + HEADER_BYTES;
        mapped.order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) {
            int off = eventBase + i * EVENT_BYTES;
            mapped.putLong(off, windowTUs[i]);
            mapped.putShort(off + 8, (short) windowX[i]);
            mapped.putShort(off + 10, (short) windowY[i]);
            mapped.put(off + 12, windowP[i]);
            mapped.put(off + 13, (byte) 0);
            mapped.put(off + 14, (byte) 0);
            mapped.put(off + 15, (byte) 0);
        }
        writeEventHeader(slot, seq, width, height, n, lastTimestampUs);
        mapped.force();
        String json = String.format(
                "{\"type\":\"FRAME_READY\",\"seq\":%d,\"width\":%d,\"height\":%d,\"event_count\":%d,\"dtype\":\"EVENT\",\"buffer_index\":%d,\"timestamp_us\":%d,\"event_bytes\":%d}",
                seq, width, height, n, slot, lastTimestampUs, EVENT_BYTES);
        queueNotify(json);
        resetEventWindow();
    }

    private void writeU8Header(int slot, int seq, int width, int height, long timestampStartUs, long timestampEndUs) {
        int base = slot * slotSizeU8(width, height);
        mapped.order(ByteOrder.LITTLE_ENDIAN);
        mapped.put(base, MAGIC[0]);
        mapped.put(base + 1, MAGIC[1]);
        mapped.put(base + 2, MAGIC[2]);
        mapped.put(base + 3, MAGIC[3]);
        mapped.putShort(base + 4, (short) PROTOCOL_VERSION);
        mapped.putShort(base + 6, (short) 0);
        mapped.putInt(base + 12, width);
        mapped.putInt(base + 16, height);
        mapped.putInt(base + 20, width);
        mapped.putShort(base + 24, (short) 1);
        mapped.putShort(base + 26, (short) DTYPE_U8);
        mapped.putLong(base + 28, timestampEndUs);
        mapped.putLong(base + 36, timestampStartUs);
        mapped.putInt(base + 8, seq);
    }

    private void writeEventHeader(int slot, int seq, int width, int height, int eventCount, long timestampUs) {
        int base = slot * slotSizeEvents(mappedMaxEvents);
        mapped.order(ByteOrder.LITTLE_ENDIAN);
        mapped.put(base, MAGIC[0]);
        mapped.put(base + 1, MAGIC[1]);
        mapped.put(base + 2, MAGIC[2]);
        mapped.put(base + 3, MAGIC[3]);
        mapped.putShort(base + 4, (short) PROTOCOL_VERSION);
        writeFileSourceId(mapped, base, eventFileSourceId);
        mapped.putInt(base + 12, width);
        mapped.putInt(base + 16, height);
        mapped.putInt(base + 20, eventCount);
        mapped.putShort(base + 24, (short) EVENT_BYTES);
        mapped.putShort(base + 26, (short) DTYPE_EVENT);
        mapped.putLong(base + 28, timestampUs);
        mapped.putInt(base + 36, mappedMaxEvents);
        mapped.putInt(base + 8, seq);
    }

    private long fileSourceId() {
        AEViewer viewer = chip == null ? null : chip.getAeViewer();
        return viewer == null ? 0 : viewer.getFileSourceId();
    }

    private static void writeFileSourceId(ByteBuffer buffer, int base, long sourceId) {
        buffer.putShort(base + 6, sourceId == 0 ? (short) 0 : HAS_FILE_SOURCE_ID);
        buffer.putLong(base + FILE_SOURCE_ID_OFFSET, sourceId);
    }

    private void queueNotify(String json) {
        pendingNotify.add(json);
        while (pendingNotify.size() > NOTIFY_QUEUE_LIMIT) {
            pendingNotify.poll();
        }
        synchronized (notifyLock) {
            notifyLock.notifyAll();
        }
    }

    private void startControlServer() throws IOException {
        stopControlServer();
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), controlPort), 8);
        serverSocket = ss;
        notePortBound(controlPort, "DVS");
        acceptThread = new Thread(this::acceptLoop, "DNNOutputViaSharedMemory-accept");
        acceptThread.setDaemon(true);
        notifyThread = new Thread(this::notifyLoop, "DNNOutputViaSharedMemory-notify");
        notifyThread.setDaemon(true);
        acceptThread.start();
        notifyThread.start();
        log.info("DNNOutputViaSharedMemory control server listening on 127.0.0.1:" + controlPort);
    }

    private void stopControlServer() {
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            int bound = ss.getLocalPort();
            notePortReleased(bound > 0 ? bound : controlPort);
            try {
                ss.close();
            } catch (IOException e) {
                log.fine("closing control server: " + e);
            }
            log.info("DNNOutputViaSharedMemory control server closed on 127.0.0.1:"
                    + (bound > 0 ? bound : controlPort));
        }
        Thread acc = acceptThread;
        acceptThread = null;
        if (acc != null) {
            acc.interrupt();
            try {
                acc.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Thread ntf = notifyThread;
        notifyThread = null;
        if (ntf != null) {
            ntf.interrupt();
            synchronized (notifyLock) {
                notifyLock.notifyAll();
            }
            try {
                ntf.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        for (Socket s : clients) {
            try {
                s.close();
            } catch (IOException e) {
                log.fine("closing client: " + e);
            }
        }
        clients.clear();
    }

    private void acceptLoop() {
        while (serverSocket != null && !serverSocket.isClosed()) {
            try {
                Socket s = serverSocket.accept();
                s.setTcpNoDelay(true);
                s.setSoTimeout(0);
                pruneClosedClients(clients);
                clients.add(s);
                sendLine(s, helloJson());
                logClientConnected("Python control client connected from " + s.getRemoteSocketAddress()
                        + " (" + clients.size() + " clients)", false);
            } catch (SocketException e) {
                if (serverSocket == null || serverSocket.isClosed()) {
                    break;
                }
                log.fine("accept: " + e);
            } catch (IOException e) {
                if (serverSocket == null || serverSocket.isClosed()) {
                    break;
                }
                log.warning("accept failed: " + e);
            }
        }
    }

    private void notifyLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            String msg = pendingNotify.poll();
            if (msg == null) {
                synchronized (notifyLock) {
                    if (pendingNotify.isEmpty()) {
                        try {
                            notifyLock.wait(200);
                        } catch (InterruptedException e) {
                            break;
                        }
                    }
                }
                pruneClosedClients(clients);
                continue;
            }
            broadcast(msg);
        }
    }

    private void broadcast(String jsonLine) {
        Iterator<Socket> it = clients.iterator();
        while (it.hasNext()) {
            Socket s = it.next();
            if (!sendLine(s, jsonLine)) {
                clients.remove(s);
                try {
                    s.close();
                } catch (IOException e) {
                    log.fine("closing dead client: " + e);
                }
            }
        }
    }

    private boolean sendLine(Socket s, String jsonLine) {
        try {
            OutputStream out = s.getOutputStream();
            out.write((jsonLine + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        } catch (IOException e) {
            log.fine("control write failed: " + e);
            return false;
        }
    }

    private String helloJson() {
        if (outputMode == OutputMode.EventPackets) {
            return String.format(
                    "{\"type\":\"HELLO\",\"version\":%d,\"kind\":\"event_window\",\"path\":\"%s\",\"width\":%d,\"height\":%d,\"header_bytes\":%d,\"num_buffers\":%d,\"event_bytes\":%d,\"max_events\":%d,\"dtype\":\"EVENT\"}",
                    PROTOCOL_VERSION, jsonEscape(mmapPath), chipWidth(), chipHeight(), HEADER_BYTES, NUM_BUFFERS,
                    EVENT_BYTES, mappedMaxEvents > 0 ? mappedMaxEvents : maxEvents);
        }
        return String.format(
                "{\"type\":\"HELLO\",\"version\":%d,\"path\":\"%s\",\"width\":%d,\"height\":%d,\"header_bytes\":%d,\"num_buffers\":%d,\"channels\":1,\"dtype\":\"U8\"}",
                PROTOCOL_VERSION, jsonEscape(mmapPath), getOutputImageWidth(), getOutputImageHeight(), HEADER_BYTES, NUM_BUFFERS_FRAMES);
    }

    private static String jsonEscape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /**
     * Built only when the canvas asks (overlay preference on). Do not call from the publish path.
     */
    public String getOverlayText() {
        if (!isFilterEnabled()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(96);
        sb.append("Writing mmap  ").append(outputMode);
        sb.append('\n');
        if (!publisherRunning.get() || mapped == null) {
            sb.append("not publishing");
            if (lastError != null && !lastError.isEmpty()) {
                sb.append("  ").append(lastError);
            }
        } else if (outputMode == OutputMode.EventPackets) {
            sb.append(Math.max(0, nextSeq - 1)).append(" windows  ");
            sb.append(chipWidth()).append('x').append(chipHeight());
            sb.append("  TCP :").append(controlPort);
            int n = clients.size();
            sb.append("  (").append(n).append(n == 1 ? " client)" : " clients)");
        } else {
            sb.append(Math.max(0, nextSeq - 1)).append(" frames  ");
            sb.append(getOutputImageWidth()).append('x').append(getOutputImageHeight());
            sb.append("  TCP :").append(controlPort);
            int n = clients.size();
            sb.append("  (").append(n).append(n == 1 ? " client)" : " clients)");
        }
        sb.append('\n').append(shortOverlayPath(mmapPath));
        if (publishAps) {
            sb.append("\nAPS ");
            if (!apsPublisherRunning.get() || apsMapped == null) {
                sb.append("not publishing");
            } else {
                sb.append(Math.max(0, apsNextSeq - 1)).append(" frames  ");
                sb.append(apsMappedWidth).append('x').append(apsMappedHeight);
                sb.append("  TCP :").append(apsControlPort);
            }
        }
        return sb.toString();
    }

    synchronized void startApsPublisher() {
        if (apsPublisherRunning.get()) {
            return;
        }
        if (skipPreviewPublish()) {
            return;
        }
        try {
            startApsControlServer();
            int width = chipWidth();
            int height = chipHeight();
            if (width > 1 && height > 1) {
                remapAps(width, height);
            }
            apsPublisherRunning.set(true);
            havePublishedApsFrame = false;
            lastError = null;
            log.info(String.format("DNNOutputViaSharedMemory APS mmap=%s  TCP=127.0.0.1:%d",
                    apsMmapPath, apsControlPort));
        } catch (IOException e) {
            stopApsControlServer();
            unmapAps(false);
            notePortBindFailure("DNN APS shared memory", apsControlPort, e);
        }
    }

    synchronized void stopApsPublisher() {
        apsPublisherRunning.set(false);
        apsPendingNotify.clear();
        stopApsControlServer();
        unmapAps(deleteMmapOnCleanup);
    }

    private void publishApsFrame(FramePacket frame) {
        if (!apsPublisherRunning.get()) {
            return;
        }
        int width = frame.getWidth();
        int height = frame.getHeight();
        short[] pixels = frame.getPixels();
        if (pixels == null || width <= 0 || height <= 0 || pixels.length < width * height) {
            return;
        }
        if (apsMapped == null || apsMappedWidth != width || apsMappedHeight != height) {
            remapAps(width, height);
        }
        if (apsMapped == null) {
            return;
        }
        long startUs = frame.getTimestampStartUs();
        long endUs = frame.getTimestampEndUs();
        // Playback and pause redraw hand the same APS frame to the filter again.
        // Publish only a new start/end timestamp pair.
        if (havePublishedApsFrame && startUs == lastPublishedApsStartUs && endUs == lastPublishedApsEndUs) {
            return;
        }
        long timestampUs = frame.getLastTimestampUs();
        int slot = (apsNextSeq & 1);
        int seq = apsNextSeq++;
        int pixelBase = slot * slotSizeU16(width, height) + HEADER_BYTES;
        apsMapped.order(ByteOrder.LITTLE_ENDIAN);
        for (int y = 0; y < height; y++) {
            int srcY = apsFlipY ? (height - 1 - y) : y;
            for (int x = 0; x < width; x++) {
                apsMapped.putShort(pixelBase + (x + width * y) * 2, pixels[x + width * srcY]);
            }
        }
        writeU16Header(slot, seq, width, height, timestampUs);
        havePublishedApsFrame = true;
        lastPublishedApsStartUs = startUs;
        lastPublishedApsEndUs = endUs;
        apsMapped.force();
        String json = String.format(
                "{\"type\":\"FRAME_READY\",\"seq\":%d,\"width\":%d,\"height\":%d,\"channels\":1,\"dtype\":\"U16\",\"buffer_index\":%d,\"timestamp_us\":%d,\"stride_bytes\":%d}",
                seq, width, height, slot, timestampUs, width * 2);
        queueApsNotify(json);
    }

    private void remapAps(int width, int height) {
        if (width <= 0 || height <= 0) {
            return;
        }
        if (apsMapped != null && apsMappedWidth == width && apsMappedHeight == height) {
            return;
        }
        unmapAps(false);
        try {
            File f = new File(apsMmapPath);
            File parent = f.getParentFile();
            if (parent != null) {
                parent.mkdirs();
            }
            long size = fileSizeU16(width, height);
            apsMmapFile = new RandomAccessFile(f, "rw");
            apsMmapFile.setLength(size);
            apsMmapChannel = apsMmapFile.getChannel();
            apsMapped = apsMmapChannel.map(FileChannel.MapMode.READ_WRITE, 0, size);
            apsMapped.order(ByteOrder.LITTLE_ENDIAN);
            apsMappedWidth = width;
            apsMappedHeight = height;
            for (int s = 0; s < NUM_BUFFERS; s++) {
                writeU16Header(s, 0, width, height, 0);
            }
            apsMapped.force();
            log.info(String.format("mapped %s (%d bytes, 2 x %dx%d uint16)", apsMmapPath, size, width, height));
        } catch (IOException e) {
            log.warning("could not map " + apsMmapPath + ": " + e);
            unmapAps(false);
        }
    }

    private void writeU16Header(int slot, int seq, int width, int height, long timestampUs) {
        int base = slot * slotSizeU16(width, height);
        apsMapped.order(ByteOrder.LITTLE_ENDIAN);
        apsMapped.put(base, MAGIC[0]);
        apsMapped.put(base + 1, MAGIC[1]);
        apsMapped.put(base + 2, MAGIC[2]);
        apsMapped.put(base + 3, MAGIC[3]);
        apsMapped.putShort(base + 4, (short) PROTOCOL_VERSION);
        writeFileSourceId(apsMapped, base, fileSourceId());
        apsMapped.putInt(base + 12, width);
        apsMapped.putInt(base + 16, height);
        apsMapped.putInt(base + 20, width);
        apsMapped.putShort(base + 24, (short) 1);
        apsMapped.putShort(base + 26, (short) DTYPE_U16);
        apsMapped.putLong(base + 28, timestampUs);
        apsMapped.putInt(base + 8, seq);
    }

    private void unmapAps(boolean deleteFile) {
        closeMappedBuffer(apsMapped);
        apsMapped = null;
        apsMappedWidth = 0;
        apsMappedHeight = 0;
        if (apsMmapChannel != null) {
            try {
                apsMmapChannel.close();
            } catch (IOException e) {
                log.fine("closing APS mmap channel: " + e);
            }
            apsMmapChannel = null;
        }
        if (apsMmapFile != null) {
            try {
                apsMmapFile.close();
            } catch (IOException e) {
                log.fine("closing APS mmap file: " + e);
            }
            apsMmapFile = null;
        }
        if (deleteFile && apsMmapPath != null) {
            File f = new File(apsMmapPath);
            if (f.exists() && !f.delete()) {
                log.fine("could not delete mmap file " + apsMmapPath + " (still mapped by another process?)");
            }
        }
    }

    private void queueApsNotify(String json) {
        apsPendingNotify.add(json);
        while (apsPendingNotify.size() > NOTIFY_QUEUE_LIMIT) {
            apsPendingNotify.poll();
        }
        synchronized (apsNotifyLock) {
            apsNotifyLock.notifyAll();
        }
    }

    private void startApsControlServer() throws IOException {
        stopApsControlServer();
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), apsControlPort), 8);
        apsServerSocket = ss;
        notePortBound(apsControlPort, "APS");
        apsAcceptThread = new Thread(this::apsAcceptLoop, "DNNOutputViaSharedMemory-aps-accept");
        apsAcceptThread.setDaemon(true);
        apsNotifyThread = new Thread(this::apsNotifyLoop, "DNNOutputViaSharedMemory-aps-notify");
        apsNotifyThread.setDaemon(true);
        apsAcceptThread.start();
        apsNotifyThread.start();
        log.info("DNNOutputViaSharedMemory APS control server listening on 127.0.0.1:" + apsControlPort);
    }

    private void stopApsControlServer() {
        ServerSocket ss = apsServerSocket;
        apsServerSocket = null;
        if (ss != null) {
            int bound = ss.getLocalPort();
            notePortReleased(bound > 0 ? bound : apsControlPort);
            try {
                ss.close();
            } catch (IOException e) {
                log.fine("closing APS control server: " + e);
            }
            log.info("DNNOutputViaSharedMemory APS control server closed on 127.0.0.1:"
                    + (bound > 0 ? bound : apsControlPort));
        }
        Thread acc = apsAcceptThread;
        apsAcceptThread = null;
        if (acc != null) {
            acc.interrupt();
            try {
                acc.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        Thread ntf = apsNotifyThread;
        apsNotifyThread = null;
        if (ntf != null) {
            ntf.interrupt();
            synchronized (apsNotifyLock) {
                apsNotifyLock.notifyAll();
            }
            try {
                ntf.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        for (Socket s : apsClients) {
            try {
                s.close();
            } catch (IOException e) {
                log.fine("closing APS client: " + e);
            }
        }
        apsClients.clear();
    }

    private void apsAcceptLoop() {
        while (apsServerSocket != null && !apsServerSocket.isClosed()) {
            try {
                Socket s = apsServerSocket.accept();
                s.setTcpNoDelay(true);
                s.setSoTimeout(0);
                pruneClosedClients(apsClients);
                apsClients.add(s);
                sendLine(s, apsHelloJson());
                logClientConnected("APS control client connected from " + s.getRemoteSocketAddress()
                        + " (" + apsClients.size() + " clients)", true);
            } catch (SocketException e) {
                if (apsServerSocket == null || apsServerSocket.isClosed()) {
                    break;
                }
                log.fine("APS accept: " + e);
            } catch (IOException e) {
                if (apsServerSocket == null || apsServerSocket.isClosed()) {
                    break;
                }
                log.warning("APS accept failed: " + e);
            }
        }
    }

    private void apsNotifyLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            String msg = apsPendingNotify.poll();
            if (msg == null) {
                synchronized (apsNotifyLock) {
                    if (apsPendingNotify.isEmpty()) {
                        try {
                            apsNotifyLock.wait(200);
                        } catch (InterruptedException e) {
                            break;
                        }
                    }
                }
                pruneClosedClients(apsClients);
                continue;
            }
            Iterator<Socket> it = apsClients.iterator();
            while (it.hasNext()) {
                Socket s = it.next();
                if (!sendLine(s, msg)) {
                    apsClients.remove(s);
                    try {
                        s.close();
                    } catch (IOException e) {
                        log.fine("closing dead APS client: " + e);
                    }
                }
            }
        }
    }

    private String apsHelloJson() {
        int width = apsMappedWidth > 0 ? apsMappedWidth : chipWidth();
        int height = apsMappedHeight > 0 ? apsMappedHeight : chipHeight();
        return String.format(
                "{\"type\":\"HELLO\",\"version\":%d,\"kind\":\"aps_frame\",\"path\":\"%s\",\"width\":%d,\"height\":%d,\"header_bytes\":%d,\"num_buffers\":%d,\"channels\":1,\"dtype\":\"U16\"}",
                PROTOCOL_VERSION, jsonEscape(apsMmapPath), width, height, HEADER_BYTES, NUM_BUFFERS);
    }

    private static String shortOverlayPath(String path) {
        if (path == null || path.isEmpty()) {
            return "";
        }
        if (path.length() <= 56) {
            return path;
        }
        return "…" + path.substring(path.length() - 55);
    }

    public OutputMode getOutputMode() {
        return outputMode;
    }

    public synchronized void setOutputMode(OutputMode outputMode) {
        setOutputMode(outputMode, true);
    }

    /** Changes {@code outputMode} for this run without writing the preference. */
    public synchronized void setOutputModeSession(OutputMode outputMode) {
        setOutputMode(outputMode, false);
    }

    private synchronized void setOutputMode(OutputMode outputMode, boolean persistPreference) {
        OutputMode old = this.outputMode;
        if (outputMode == null || outputMode == old) {
            return;
        }
        boolean wasRunning = publisherRunning.get();
        if (wasRunning) {
            stopPublisher();
        }
        this.outputMode = outputMode;
        if (persistPreference) {
            putString("outputMode", outputMode.name());
        }
        String oldPath = mmapPath;
        int oldPort = controlPort;
        boolean oldFlip = flipY;
        loadSettingsForMode();
        // Bind the new port before the FilterPanel writes controlPort back.
        // A property-change setter used to start the server while the publisher
        // was still stopped, then startPublisher bound the same port again.
        if (wasRunning) {
            startPublisher();
        }
        getSupport().firePropertyChange("outputMode", old, outputMode);
        getSupport().firePropertyChange("mmapPath", oldPath, mmapPath);
        getSupport().firePropertyChange("controlPort", oldPort, controlPort);
        getSupport().firePropertyChange("flipY", oldFlip, flipY);
        applyShowFramesWindow();
    }

    @Override
    protected boolean isShowFramesPreviewActive() {
        return super.isShowFramesPreviewActive() && outputMode == OutputMode.EventFrames;
    }

    /**
     * EventFrames preview. Same flag as {@link #isShowFrames()}, exposed
     * as {@code showOutput} so the control window can toggle the DVS histogram.
     */
    public boolean isShowOutput() {
        return isShowFrames();
    }

    public void setShowOutput(boolean showOutput) {
        setShowFrames(showOutput);
        putBoolean("showOutput", showOutput);
    }

    /** FilterPanel toggle: pop up the EventFrames DVS histogram. */
    public void doToggleOnShowOutput() {
        setShowOutput(true);
    }

    /** FilterPanel toggle: hide the EventFrames DVS histogram. */
    public void doToggleOffShowOutput() {
        setShowOutput(false);
    }

    @Override
    public void setShowFrames(boolean showFrames) {
        boolean old = isShowFrames();
        super.setShowFrames(showFrames);
        if (old != showFrames) {
            putBoolean("showOutput", showFrames);
            getSupport().firePropertyChange("showOutput", old, showFrames);
            if (!showFrames) {
                getSupport().firePropertyChange("doToggleOffShowOutput", Boolean.TRUE, Boolean.FALSE);
            }
        }
    }

    public String getMmapPath() {
        return mmapPath;
    }

    public synchronized void setMmapPath(String mmapPath) {
        String old = this.mmapPath;
        this.mmapPath = mmapPath;
        putString(mmapPathKey(), mmapPath);
        getSupport().firePropertyChange("mmapPath", old, mmapPath);
        if (publisherRunning.get()) {
            if (outputMode == OutputMode.EventPackets) {
                mappedWidth = 0;
                remapEvents(chipWidth(), chipHeight(), Math.max(maxEvents, targetEventsPerWindow()));
            } else {
                mappedWidth = 0;
                remapU8(getOutputImageWidth(), getOutputImageHeight());
            }
        }
    }

    public int getControlPort() {
        return controlPort;
    }

    public synchronized void setControlPort(int controlPort) {
        int port = Math.max(1, Math.min(65535, controlPort));
        int old = this.controlPort;
        this.controlPort = port;
        putInt(controlPortKey(), this.controlPort);
        getSupport().firePropertyChange("controlPort", old, this.controlPort);
        boolean listening = serverSocket != null && !serverSocket.isClosed()
                && serverSocket.getLocalPort() == this.controlPort;
        if (publisherRunning.get() && !listening) {
            try {
                startControlServer();
            } catch (IOException e) {
                notePortBindFailure("DNN shared memory", this.controlPort, e);
            }
        }
    }

    public boolean isFlipY() {
        return flipY;
    }

    public void setFlipY(boolean flipY) {
        boolean old = this.flipY;
        this.flipY = flipY;
        putBoolean(flipYKey(), flipY);
        getSupport().firePropertyChange("flipY", old, flipY);
    }

    public boolean isDeleteMmapOnCleanup() {
        return deleteMmapOnCleanup;
    }

    public void setDeleteMmapOnCleanup(boolean deleteMmapOnCleanup) {
        this.deleteMmapOnCleanup = deleteMmapOnCleanup;
        putBoolean("deleteMmapOnCleanup", deleteMmapOnCleanup);
    }

    public int getEventsPerWindow() {
        return eventsPerWindow;
    }

    public void setEventsPerWindow(int eventsPerWindow) {
        int old = this.eventsPerWindow;
        this.eventsPerWindow = Math.max(0, eventsPerWindow);
        putInt("eventsPerWindow", this.eventsPerWindow);
        getSupport().firePropertyChange("eventsPerWindow", old, this.eventsPerWindow);
    }

    public float getNumEventsPerPixel() {
        return numEventsPerPixel;
    }

    public void setNumEventsPerPixel(float numEventsPerPixel) {
        float old = this.numEventsPerPixel;
        this.numEventsPerPixel = Math.max(0.01f, numEventsPerPixel);
        putFloat("numEventsPerPixel", this.numEventsPerPixel);
        getSupport().firePropertyChange("numEventsPerPixel", old, this.numEventsPerPixel);
    }

    public EventWindowTimeSliceMethod getEventWindowTimeSliceMethod() {
        return eventWindowTimeSliceMethod;
    }

    public void setEventWindowTimeSliceMethod(EventWindowTimeSliceMethod eventWindowTimeSliceMethod) {
        EventWindowTimeSliceMethod old = this.eventWindowTimeSliceMethod;
        this.eventWindowTimeSliceMethod = eventWindowTimeSliceMethod;
        putString("eventWindowTimeSliceMethod", eventWindowTimeSliceMethod.name());
        getSupport().firePropertyChange("eventWindowTimeSliceMethod", old, eventWindowTimeSliceMethod);
    }

    public int getEventWindowDurationUs() {
        return eventWindowDurationUs;
    }

    public void setEventWindowDurationUs(int eventWindowDurationUs) {
        int old = this.eventWindowDurationUs;
        this.eventWindowDurationUs = Math.max(1, eventWindowDurationUs);
        putInt("eventWindowDurationUs", this.eventWindowDurationUs);
        getSupport().firePropertyChange("eventWindowDurationUs", old, this.eventWindowDurationUs);
    }

    public int getMaxEvents() {
        return maxEvents;
    }

    public synchronized void setMaxEvents(int maxEvents) {
        int old = this.maxEvents;
        this.maxEvents = Math.max(1, maxEvents);
        putInt("maxEvents", this.maxEvents);
        getSupport().firePropertyChange("maxEvents", old, this.maxEvents);
        if (outputMode == OutputMode.EventPackets && publisherRunning.get()) {
            int cap = Math.max(this.maxEvents, targetEventsPerWindow());
            if (mapped != null && mappedMaxEvents >= cap
                    && mappedWidth == chipWidth() && mappedHeight == chipHeight()) {
                return;
            }
            remapEvents(chipWidth(), chipHeight(), cap);
        }
    }

    public boolean isPublishAps() {
        return publishAps;
    }

    public synchronized void setPublishAps(boolean publishAps) {
        setPublishAps(publishAps, true);
    }

    /** Sets {@code publishAps} for this run without writing the preference. */
    public synchronized void setPublishApsSession(boolean publishAps) {
        setPublishAps(publishAps, false);
    }

    private synchronized void setPublishAps(boolean publishAps, boolean persistPreference) {
        boolean old = this.publishAps;
        if (publishAps == old) {
            return;
        }
        this.publishAps = publishAps;
        if (persistPreference) {
            putBoolean("publishAps", publishAps);
        }
        getSupport().firePropertyChange("publishAps", old, publishAps);
        if (publishAps) {
            if (!isFilterEnabled()) {
                if (persistPreference) {
                    setFilterEnabled(true);
                } else {
                    setFilterEnabledSession(true);
                }
            } else if (!apsPublisherRunning.get()) {
                startApsPublisher();
            }
        } else if (apsPublisherRunning.get()) {
            stopApsPublisher();
        }
    }

    public int getControlClientCount() {
        pruneClosedClients(clients);
        return clients.size();
    }

    public int getApsControlClientCount() {
        pruneClosedClients(apsClients);
        return apsClients.size();
    }

    /**
     * Drop sockets whose peer has already closed. A short-lived waiter that
     * disconnects before the next FRAME_READY would otherwise stay in the list.
     */
    private void pruneClosedClients(CopyOnWriteArrayList<Socket> list) {
        for (Socket s : list) {
            if (!peerClosed(s)) {
                continue;
            }
            list.remove(s);
            try {
                s.close();
            } catch (IOException e) {
                log.fine("closing dead client: " + e);
            }
        }
    }

    private static boolean peerClosed(Socket s) {
        if (s == null || s.isClosed() || !s.isConnected()) {
            return true;
        }
        try {
            InputStream in = s.getInputStream();
            s.setSoTimeout(1);
            int n = in.read();
            s.setSoTimeout(0);
            return n < 0;
        } catch (SocketTimeoutException e) {
            try {
                s.setSoTimeout(0);
            } catch (IOException ignored) {
            }
            return false;
        } catch (IOException e) {
            return true;
        }
    }

    private void logClientConnected(String line, boolean aps) {
        if (!log.isLoggable(Level.INFO)) {
            return;
        }
        long now = System.currentTimeMillis();
        long last = aps ? lastApsClientLogMs : lastClientLogMs;
        int suppressed = aps ? suppressedApsClientLogs : suppressedClientLogs;
        if (last != 0L && (now - last) < 2000L) {
            if (aps) {
                suppressedApsClientLogs = suppressed + 1;
            } else {
                suppressedClientLogs = suppressed + 1;
            }
            return;
        }
        if (suppressed > 0) {
            log.info(line + " (suppressed " + suppressed + " more)");
        } else {
            log.info(line);
        }
        if (aps) {
            lastApsClientLogMs = now;
            suppressedApsClientLogs = 0;
        } else {
            lastClientLogMs = now;
            suppressedClientLogs = 0;
        }
    }

    public String getApsMmapPath() {
        return apsMmapPath;
    }

    public synchronized void setApsMmapPath(String apsMmapPath) {
        String old = this.apsMmapPath;
        this.apsMmapPath = apsMmapPath;
        putString("apsMmapPath", apsMmapPath);
        getSupport().firePropertyChange("apsMmapPath", old, apsMmapPath);
        if (apsPublisherRunning.get()) {
            apsMappedWidth = 0;
            remapAps(chipWidth(), chipHeight());
        }
    }

    public int getApsControlPort() {
        return apsControlPort;
    }

    public synchronized void setApsControlPort(int apsControlPort) {
        int port = Math.max(1, Math.min(65535, apsControlPort));
        int old = this.apsControlPort;
        this.apsControlPort = port;
        putInt("apsControlPort", this.apsControlPort);
        getSupport().firePropertyChange("apsControlPort", old, this.apsControlPort);
        boolean listening = apsServerSocket != null && !apsServerSocket.isClosed()
                && apsServerSocket.getLocalPort() == this.apsControlPort;
        if (apsPublisherRunning.get() && !listening) {
            try {
                startApsControlServer();
            } catch (IOException e) {
                notePortBindFailure("DNN APS shared memory", this.apsControlPort, e);
            }
        }
    }

    public boolean isApsFlipY() {
        return apsFlipY;
    }

    public void setApsFlipY(boolean apsFlipY) {
        boolean old = this.apsFlipY;
        this.apsFlipY = apsFlipY;
        putBoolean("apsFlipY", apsFlipY);
        getSupport().firePropertyChange("apsFlipY", old, apsFlipY);
    }

    public boolean isPublisherRunning() {
        return publisherRunning.get();
    }

    public boolean isApsPublisherRunning() {
        return apsPublisherRunning.get();
    }

    public String getLastError() {
        return lastError;
    }

    private boolean skipPreviewPublish() {
        if (chip == null || !chip.isPreviewHeadless()) {
            return false;
        }
        lastError = "file preview does not publish DNN shared memory";
        log.fine(lastError + " for " + chip.getClass().getSimpleName());
        return true;
    }

    private void notePortBound(int port, String role) {
        String chipName = chip == null ? "chip" : chip.getClass().getSimpleName();
        String preview = chip != null && chip.isPreviewHeadless() ? " file preview" : "";
        BOUND_PORTS.put(port, chipName + preview + " " + role);
    }

    private void notePortReleased(int port) {
        BOUND_PORTS.remove(port);
    }

    private void notePortBindFailure(String what, int port, IOException e) {
        String owner = describePortOwner(port);
        lastError = e.toString() + (owner.isEmpty() ? "" : "; " + owner);
        log.warning("could not start " + what + " publisher on 127.0.0.1:" + port + ": " + lastError);
        warnPortBindFailed(what, port, owner, e);
    }

    static String describePortOwner(int port) {
        String inProcess = BOUND_PORTS.get(port);
        LocalPortOwner.Owner os = LocalPortOwner.findTcpListener(port);
        StringBuilder sb = new StringBuilder();
        if (inProcess != null) {
            sb.append("held in this jAER by ").append(inProcess);
        }
        if (os.found()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(os.detail);
        } else if (sb.length() == 0 && os.detail != null && !os.detail.isEmpty()) {
            sb.append(os.detail);
        }
        return sb.toString();
    }

    private void warnPortBindFailed(String what, int port, String owner, IOException e) {
        if (chip == null || chip.getAeViewer() == null || GraphicsEnvironment.isHeadless()) {
            return;
        }
        long now = System.currentTimeMillis();
        Long previous = LAST_PORT_WARNING_MS.put(port, now);
        if (previous != null && now - previous < PORT_WARNING_GAP_MS) {
            return;
        }
        AEViewer viewer = chip.getAeViewer();
        String ownerHtml = owner == null || owner.isEmpty()
                ? "The process holding that port could not be identified."
                : escapeHtml(owner);
        String html = "<html>" + escapeHtml(what) + " could not bind <code>127.0.0.1:" + port
                + "</code>.<br>" + escapeHtml(e.toString())
                + "<br><br>" + ownerHtml
                + "<br><br>Python and other consumers will not receive frames until that port is free."
                + "<br>File preview must not hold these ports. Close the other program, or stop"
                + " DNN shared memory in the other jAER window.</html>";
        Runnable show = () -> JOptionPane.showMessageDialog(viewer, html,
                "DNN shared memory port in use", JOptionPane.WARNING_MESSAGE);
        if (SwingUtilities.isEventDispatchThread()) {
            show.run();
        } else {
            SwingUtilities.invokeLater(show);
        }
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
