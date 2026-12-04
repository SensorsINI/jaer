/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package eu.seebetter.ini.chips.davis;

import java.io.Serializable;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.PriorityQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GLAutoDrawable;
import com.jogamp.opengl.GLException;
import com.jogamp.opengl.util.awt.TextRenderer;
import java.awt.Color;
import java.awt.Font;

import net.sf.jaer.Description;
import net.sf.jaer.DevelopmentStatus;
import net.sf.jaer.Help;
import net.sf.jaer.Preferred;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.PacketType;
import net.sf.jaer.eventprocessing.filter.AbstractNoiseFilter;
import net.sf.jaer.graphics.FrameAnnotater;
import net.sf.jaer.util.DrawGL;

/**
 * Cheaply suppresses (filters out) hot pixels from DVS; ie pixels that
 * continuously fire a sustained stream of events. These events are learned on
 * command, e.g. while sensor is stationary, and then the list of hot pixels is
 * filtered from the subsequent output.
 * <p>
 * jAER 3.0 typed path: {@link #processPolarity} only (DVS polarity events).
 *
 * @author tobi
 */
@Description("Cheaply suppresses (filters out) hot pixels from DVS; ie pixels that continuously fire events when when the visual input is idle.")
@Help("""
<html>
<body>
<h2>HotPixelFilter</h2>
<p>Learns a list of <b>hot pixels</b> (addresses that fire a sustained stream while the
scene is idle) and then drops those events. Cheap lookup; complementary to
<code>SpatioTemporalCorrelationFilter</code>, which is a spatiotemporal BA denoiser.</p>
<hr>
<h3>How to learn</h3>
<ol>
<li>Cover the lens, or hold a static, uninteresting scene, so only leakage / stuck pixels fire.</li>
<li>Set <code>learnTimeMs</code> (default 500&nbsp;ms) and
<code>numHotPixelsMax</code> (cap on how many addresses to keep).</li>
<li>Click <code>doLearnHotPixels</code>. Counting runs on a background thread.
The display shows <b>collecting events</b> during the interval, then
<b>computing hottest pixels</b> while the hottest addresses are chosen.
The viewer keeps running.</li>
<li>Check <b>Enabled</b> so learned addresses are filtered out. Use
<code>showHotPixels</code> to mark them on the display.</li>
</ol>
<p><code>doClearHotPixels</code> forgets the list. ON and OFF of the same pixel are
tracked separately (event type / polarity), so both can be hot.</p>
<p>Learn while the camera is stationary; motion during learning will mark real edges as hot.
Pixels that fire only once during the interval are ignored. Cover the lens so the
collected set stays the stuck pixels, not the whole array.</p>
<h3>Hash set or 2D array</h3>
<p><code>use2DBooleanArray</code> is only the lookup used <b>after</b> learning, on every
event. It does not change how long Learn takes.</p>
<ul>
<li><b>Off — hash set (default).</b> One entry per hot <code>(x, y, polarity)</code>.
Memory grows only with the hot list (on the order of 100&nbsp;bytes each). ON and OFF
stay independent. Use this for the default cap (<code>numHotPixelsMax</code> 1000)
and up to a few thousand hot pixels. On a 960×720 sensor that list is a tiny
fraction of the array, and the hash table stays in cache.</li>
<li><b>On — 2D mask.</b> One byte per pixel, width×height, whether you learned 10
addresses or 100&nbsp;000 (about 0.7&nbsp;MB on 960×720). Each event is an array index.
Faster once the hot list is large — tens of thousands or more — because a hash
set of that size no longer fits in cache. Both polarities are still stored
(separate bits in that byte).</li>
</ul>
<p>Leave <code>use2DBooleanArray</code> off unless you raise <code>numHotPixelsMax</code>
into the tens of thousands.</p>
</body>
</html>
""")
@DevelopmentStatus(DevelopmentStatus.Status.Stable)
public class HotPixelFilter extends AbstractNoiseFilter implements FrameAnnotater {

    @Preferred
    private int numHotPixelsMax = getInt("numHotPixelsMax", 1000);
    private final HotPixelSet hotPixelSet = new HotPixelSet();
    @Preferred
    private boolean showHotPixels = getBoolean("showHotPixels", true);
    private boolean showHotPixelsNumber = getBoolean("showHotPixelsNumber", true);
    private float showHotPixelsNumberYLocation = getFloat("showHotPixelsNumberYLocation", 0f);
    private float showHotPixelsAlpha = getFloat("showHotPixelsAlpha", .5f);
    private int showHotPixelsRadius = getInt("showHotPixelsRadius", 1);
    private static final String STATUS_COLLECTING = "collecting events";
    private static final String STATUS_COMPUTING = "computing hottest pixels";
    @Preferred
    private int learnTimeMs = getInt("learnTimeMs", 500);
    private boolean learnHotPixels = false, learningStarted = false;
    private boolean learnWindowDone = false;
    private int learningStartedTimestamp = 0;
    /** Shown on the chip display and in {@link #infoString()} while a learn is in progress. */
    private volatile String learnStatusMessage;
    /** Bumped to drop a learn whose background task has not finished. */
    private volatile int learnGeneration;
    private ExecutorService learnExecutor;
    /**
     * Packed {@code (pixelKey, address)} pairs filled on the view thread.
     * Packet event objects are reused, so the background counter must not keep those references.
     */
    private int[] learnCopy = new int[4096];
    private int learnCopyCount;
    /** Touched only on {@link #learnExecutor}. */
    private CollectedAddresses workerCounts;
    private int workerCountsGeneration = -1;
    protected boolean use2DBooleanArray = getBoolean("use2DBooleanArray", false);
    /**
     * Per-pixel polarity mask when {@link #use2DBooleanArray} is on.
     * Bit 0 = type 0 (OFF), bit 1 = type 1 (ON). Java packs a {@code boolean[]}
     * as one byte per cell, so this is the same size as a boolean frame and
     * still keeps ON and OFF distinct.
     */
    byte[][] hotPixelArray = null;

    /**
     * Stores a single hot pixel: cooked {@code x,y} plus polarity {@code type}
     * (0=OFF, 1=ON for DVS). Identity must not use {@link BasicEvent#address}:
     * jAER 3.0 typed USB packets often leave that field 0, which would make
     * every event look like the same hot pixel and filter the whole stream.
     */
    private static class HotPixel implements Serializable { // static to avoid having this reference to enclosing class

        private static final long serialVersionUID = 3283393964235107656L;
        int x, y, address, type;
        volatile int count;

        HotPixel(final int x, final int y, final int type, final int address) {
            this.x = x;
            this.y = y;
            this.type = type;
            this.address = address;
            count = 1;
        }

        HotPixel(final BasicEvent e) {
            this(e.x, e.y, e.getType(), e.address);
        }

        void setFrom(final BasicEvent e) {
            x = e.x;
            y = e.y;
            type = e.getType();
            address = e.address;
        }

        int incrementCount() {
            count++;
            return count;
        }

        /**
         * Equals another HotPixel or event by cooked x, y, and type (polarity).
         */
        @Override
        public boolean equals(final Object obj) {
            if (obj instanceof BasicEvent) {
                final BasicEvent e = (BasicEvent) obj;
                return e.x == x && e.y == y && e.getType() == type;
            } else if (obj instanceof HotPixel) {
                final HotPixel p = (HotPixel) obj;
                return p.x == x && p.y == y && p.type == type;
            } else {
                return false;
            }
        }

        @Override
        public String toString() {
            return String.format("(%d,%d), type=%d, addr=%,d, count=%,d", x, y, type, address, count);
        }

        @Override
        public int hashCode() {
            return (type << 24) ^ (x << 12) ^ y;
        }
    }

    private static class HotPixelSet extends HashSet<HotPixel> {

        /**
         *
         */
        private static final long serialVersionUID = -1623414435560460344L;
        /** Reused HashSet probe so LIVE lookup does not allocate a HotPixel per event. */
        private transient HotPixel probe;

        private HotPixel probe() {
            HotPixel p = probe;
            if (p == null) {
                p = new HotPixel(0, 0, 0, 0);
                probe = p;
            }
            return p;
        }

        boolean contains(final BasicEvent e) {
            final HotPixel p = probe();
            p.setFrom(e);
            return super.contains(p);
        }

        boolean contains(final HotPixel e) {
            return super.contains(e);
        }

        void storePrefs(HotPixelFilter f) {
            try {
                // Serialize to a byte array
                f.putObject("HotPixelSet", this);
            } catch (final Exception e) {
                e.printStackTrace();
            }

        }

        @Override
        public boolean add(HotPixel e) {
//            if(contains(e)){
//                log.finer(String.format("already have hot pixel %s",e.toString()));
//                return false;
//            }
            return super.add(e);
        }

        void loadPrefs(HotPixelFilter f) {
            try {
                HotPixelSet hotPixelSet = (HotPixelSet) f.getObject("HotPixelSet", new HotPixelSet());
                if (hotPixelSet.isEmpty()) {
                    f.log.fine("no hot pixels loaded");
                } else {
                    clear();
                    for (final HotPixel hotPixel : hotPixelSet) {
                        // Prefs saved before type was stored default type=0; recover ON/OFF from DAVIS/DVS LSB.
                        if (hotPixel.address != 0) {
                            hotPixel.type = hotPixel.address & 1;
                        }
                        add(hotPixel);
                    }
                }
            } catch (final Throwable err) {
                f.log.warning("while loading old HotPixel set, caught Exception or Error; ignoring old hot pixel set");
                // err.printStackTrace();
            }
        }
    }

    /**
     * Temporary HashMap from packed (x,y,type) to HotPixel counts during learning.
     */
    private class CollectedAddresses extends HashMap<Integer, HotPixel> {

        private static final long serialVersionUID = -6475553583527981272L;

        public CollectedAddresses(final int initialCapacity) {
            super(initialCapacity);
        }

    }

    public HotPixelFilter(final AEChip chip) {
        super(chip);
        setPropertyTooltip(TT_FILT_CONTROL, "numHotPixelsMax", "maximum number of hot pixels");
        setPropertyTooltip(TT_FILT_CONTROL, "learnTimeMs", "how long to accumulate events during learning of hot pixels");
        setPropertyTooltip(TT_FILT_CONTROL, "doLearnHotPixels", "Learn which pixels are hot. Display shows \"collecting events\", then \"computing hottest pixels\", on a background thread");
        setPropertyTooltip(TT_FILT_CONTROL, "doClearHotPixels", "clear list of hot pixels");
        setPropertyTooltip(TT_FILT_CONTROL, "use2DBooleanArray", "<html>Lookup after learning (does not change Learn time)."
                + "<br><b>Off (default): hash set</b> — one entry per hot (x, y, polarity). Best up to a few thousand hot pixels; ON and OFF stay independent."
                + "<br><b>On: 2D mask</b> — one byte per pixel (about 0.7&nbsp;MB on 960×720) no matter how short the list. Faster when the hot list is tens of thousands or more.");
        setPropertyTooltip(TT_DISP, "showHotPixels", "<html>Label the hot pixels graphically;<br>pixels can have both ON and OFF hot pixels.<br>Only if both are hot is the alpha 0.5");
        setPropertyTooltip(TT_DISP, "showHotPixelsNumber", "Show number of hot pixels and percentage of all cells");
        setPropertyTooltip(TT_DISP, "showHotPixelsFontSize", "Font size for number of hot pixels");
        setPropertyTooltip(TT_DISP, "showHotPixelsNumberYLocation", "y location of text as fraction of array size");
        setPropertyTooltip(TT_DISP, "showHotPixelsAlpha", "Alpha transparency used to draw hot pixels");
        setPropertyTooltip(TT_DISP, "showHotPixelsRadius", "Radius used to render hot pixels (make >0 to show only a few)");
        hideProperty("correlationTimeS");
        hideProperty("sigmaDistPixels");
        hideProperty("subsampleBy");
        hideProperty("letFirstEventThrough");
        hideProperty("antiCasualEnabled");
        hideProperty("adaptiveFilteringEnabled");

    }

    @Override
    public boolean accepts(PacketType type) {
        return type == PacketType.POLARITY;
    }

    /**
     * Legacy / mixed-packet path; delegates to {@link #processPolarity}.
     */
    @Override
    synchronized public EventPacket<? extends BasicEvent> filterPacket(final EventPacket<? extends BasicEvent> in) {
        return processPolarity(in);
    }

    /**
     * jAER 3.0 typed polarity path: learn and suppress hot DVS pixels.
     */
    @Override
    synchronized public EventPacket<? extends BasicEvent> processPolarity(final EventPacket<? extends BasicEvent> in) {
        super.filterPacket(in);
        for (final BasicEvent e : in) {
            // Process special events too when classifying under NoiseTesterFilter
            // (v2e labels noise as special). Skip only null/filteredOut/OOB.
            if ((e == null) || e.isFilteredOut() || (e.x >= chip.getSizeX()) || (e.y >= chip.getSizeY())) {
                continue;
            }
            // Skip special/external events in normal use. Under NTF, special = labeled noise
            // and must be processed for filterIn/Out (still not used for hot-pixel learning).
            if (e.isSpecial() && !signalNoiseClassificationEnabled) {
                continue;
            }
            totalEventCount++;
            if (learnHotPixels && !e.isSpecial()) {
                if (learningStarted) {
                    // Timer starts on the first real event. That event is not counted.
                    learningStarted = false;
                    learningStartedTimestamp = e.timestamp;
                    hotPixelSet.clear();
                    clearHotPixelArray();
                    learnStatusMessage = STATUS_COLLECTING;
                } else if ((e.timestamp - learningStartedTimestamp) > (learnTimeMs << 10)) { // ms to us is <<10 approx
                    learnHotPixels = false;
                    learnWindowDone = true;
                } else {
                    // Copy cooked x,y,type. The packet reuses this BasicEvent on the next packet.
                    appendLearnPair(pixelKey(e.x, e.y, e.getType()), e.address);
                }
            }
            // process event
            if (isHotPixel(e)) {
                filterOut(e);
            } else {
                filterIn(e);
            }
        }
        if ((learnCopyCount > 0) || learnWindowDone) {
            submitLearnBatch(learnWindowDone);
            learnWindowDone = false;
        }
        return in;
    }

    @Override
    synchronized public void resetFilter() {
        cancelBackgroundLearn();
    }

    @Override
    synchronized public void cleanup() {
        cancelBackgroundLearn();
        if (learnExecutor != null) {
            learnExecutor.shutdownNow();
            learnExecutor = null;
        }
        super.cleanup();
    }

    @Override
    synchronized public void setFilterEnabled(final boolean enabled) {
        super.setFilterEnabled(enabled);
        if (!enabled) {
            cancelBackgroundLearn();
        }
    }

    synchronized public void doClearHotPixels() {
        cancelBackgroundLearn();
        hotPixelSet.clear();
        clearHotPixelArray();
    }

    @Override
    public void initFilter() {
        super.initFilter();
        hotPixelSet.loadPrefs(this);
        if (use2DBooleanArray) {
            fillHotPixelArrayFromHotPixelSet();
        }
        removeNoiseFilterControl();
    }

    /**
     * @return the numHotPixelsMax
     */
    public int getNumHotPixelsMax() {
        return numHotPixelsMax;
    }

    /**
     * @param numHotPixelsMax the numHotPixelsMax to set
     */
    public void setNumHotPixelsMax(final int numHotPixelsMax) {
        this.numHotPixelsMax = numHotPixelsMax;
        putInt("numHotPixelsMax", numHotPixelsMax);
        int n = getNumHotPixelsMax();
        float percent = 100 * (float) n / (chip.getNumCells());
        getFilterPanel().displayTooltip("numHotPixelsMax", String.format("%.1f%% of all event addresses", percent));
    }

    synchronized public void doLearnHotPixels() {
        learnGeneration++;
        learnHotPixels = true;
        learningStarted = true;
        learnWindowDone = false;
        learnCopyCount = 0;
        learnStatusMessage = STATUS_COLLECTING;
        ensureLearnExecutor();
    }

    @Override
    public String infoString() {
        final String s = camelCaseClassname();
        final String status = learnStatusMessage;
        if (status != null) {
            return s + ": " + status;
        }
        return String.format("%s: numHot=%,d/%,d max", s, getCurrentNumHotPixels(), numHotPixelsMax);
    }

    @Override
    public void annotate(final GLAutoDrawable drawable) {
        super.annotate(drawable);
        final GL2 gl = drawable.getGL().getGL2();
        final String status;
        final HotPixel[] draw;
        synchronized (this) {
            status = learnStatusMessage;
            draw = showHotPixels ? hotPixelSet.toArray(new HotPixel[0]) : null;
        }
        if (showHotPixels && (draw != null) && (draw.length > 0)) {
            try {
                gl.glEnable(GL.GL_BLEND);
                gl.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA);
                gl.glBlendEquation(GL.GL_FUNC_ADD);
            } catch (final GLException e) {
                e.printStackTrace();
                showHotPixels = false;
            }
            gl.glColor4f(.1f, .1f, 1f, showHotPixelsAlpha);
            gl.glLineWidth(1f);
            for (final HotPixel p : draw) { // note that pixels can have ON and OFF hot pixels, only if both are hot then the color is saturated
                gl.glRectf(p.x - showHotPixelsRadius, p.y - showHotPixelsRadius, p.x + 1 + showHotPixelsRadius, p.y + 1 + showHotPixelsRadius);
            }
        }
        final float textY = chip.getSizeY() * getShowHotPixelsNumberYLocation();
        final float fontSize = getShowFilteringStatisticsFontSize();
        if (status != null) {
            final float statusY = showHotPixelsNumber ? textY + fontSize + 2f : textY;
            gl.glPushMatrix();
            DrawGL.drawStringDropShadow(fontSize, 1, statusY, 0, Color.yellow, status);
            gl.glPopMatrix();
        }
        if (showHotPixelsNumber) {
            final int n = (draw != null) ? draw.length : getCurrentNumHotPixels();
            final float percent = 100 * (float) n / (chip.getNumCells());
            final String s = String.format("%,d hot pixels (%.1f%%)", n, percent);
            gl.glPushMatrix();
            DrawGL.drawStringDropShadow(fontSize, 1, textY, 0, Color.white, s);
            gl.glPopMatrix();
        }
    }

    protected int getCurrentNumHotPixels() {
        synchronized (this) {
            return hotPixelSet.size();
        }
    }

    /**
     * @return the showHotPixels
     */
    public boolean isShowHotPixels() {
        return showHotPixels;
    }

    /**
     * @param showHotPixels the showHotPixels to set
     */
    public void setShowHotPixels(final boolean showHotPixels) {
        this.showHotPixels = showHotPixels;
        putBoolean("showHotPixels", showHotPixels);
    }

    /**
     * @return the learnTimeMs
     */
    public int getLearnTimeMs() {
        return learnTimeMs;
    }

    /**
     * @param learnTimeMs the learnTimeMs to set
     */
    public void setLearnTimeMs(final int learnTimeMs) {
        this.learnTimeMs = learnTimeMs;
        putInt("learnTimeMs", learnTimeMs);
    }

    /**
     * @return the use2DBooleanArray
     */
    public boolean isUse2DBooleanArray() {
        return use2DBooleanArray;
    }

    /**
     * @param use2DBooleanArray the use2DBooleanArray to set
     */
    synchronized public void setUse2DBooleanArray(final boolean use2DBooleanArray) {
        this.use2DBooleanArray = use2DBooleanArray;
        putBoolean("use2DBooleanArray", use2DBooleanArray);
        if (use2DBooleanArray && hotPixelSet != null) {
            fillHotPixelArrayFromHotPixelSet();
        }
    }

    /**
     * Unique map key for a DVS cell (x, y, polarity type). Type is 0 or 1 for
     * ON/OFF; x and y fit in 12 bits for current chips.
     */
    private static int pixelKey(final int x, final int y, final int type) {
        return (type << 24) | ((x & 0xfff) << 12) | (y & 0xfff);
    }

    /**
     * Drop a learn that has not finished. Does not clear the published hot-pixel list.
     * The list is cleared when the next collection interval actually starts.
     */
    private void cancelBackgroundLearn() {
        learnGeneration++;
        learnHotPixels = false;
        learningStarted = false;
        learnWindowDone = false;
        learnCopyCount = 0;
        learnStatusMessage = null;
    }

    private void ensureLearnExecutor() {
        if ((learnExecutor == null) || learnExecutor.isShutdown()) {
            learnExecutor = Executors.newSingleThreadExecutor(r -> {
                final Thread t = new Thread(r, "HotPixelFilter-learn");
                t.setDaemon(true);
                return t;
            });
        }
    }

    private void appendLearnPair(final int key, final int address) {
        final int need = (learnCopyCount + 1) * 2;
        if (need > learnCopy.length) {
            learnCopy = Arrays.copyOf(learnCopy, Math.max(need, learnCopy.length * 2));
        }
        learnCopy[learnCopyCount * 2] = key;
        learnCopy[learnCopyCount * 2 + 1] = address;
        learnCopyCount++;
    }

    /** Hand the view-thread copy to the counter. {@code finish} closes the learn window. */
    private void submitLearnBatch(final boolean finish) {
        final int pairs = learnCopyCount;
        final int[] data = (pairs == 0) ? null : Arrays.copyOf(learnCopy, pairs * 2);
        learnCopyCount = 0;
        if (finish && (learnCopy.length > 4096)) {
            learnCopy = new int[4096];
        }
        final int generation = learnGeneration;
        final int limit = numHotPixelsMax;
        final boolean use2d = use2DBooleanArray;
        ensureLearnExecutor();
        learnExecutor.execute(() -> countBatch(data, pairs, finish, generation, limit, use2d));
    }

    /**
     * Runs on {@link #learnExecutor}. Counts this batch, and on {@code finish} selects the hottest pixels.
     * Earlier batches for the same generation are already applied because the executor is single-threaded.
     */
    private void countBatch(final int[] data, final int pairs, final boolean finish, final int generation, final int limit, final boolean use2d) {
        try {
            synchronized (this) {
                if (generation != learnGeneration) {
                    dropWorkerCounts(generation);
                    return;
                }
                if (!finish) {
                    learnStatusMessage = STATUS_COLLECTING;
                }
            }
            if ((workerCounts == null) || (workerCountsGeneration != generation)) {
                workerCounts = new CollectedAddresses(Math.max(16, chip.getNumCells() / 10));
                workerCountsGeneration = generation;
            }
            if (data != null) {
                for (int i = 0; i < pairs; i++) {
                    final int key = data[i * 2];
                    final int addr = data[i * 2 + 1];
                    final HotPixel existing = workerCounts.get(key);
                    if (existing != null) {
                        existing.incrementCount();
                    } else {
                        final int type = key >>> 24;
                        final int x = (key >> 12) & 0xfff;
                        final int y = key & 0xfff;
                        workerCounts.put(key, new HotPixel(x, y, type, addr));
                    }
                }
            }
            if (generation != learnGeneration) {
                dropWorkerCounts(generation);
                return;
            }
            if (!finish) {
                return;
            }
            synchronized (this) {
                if (generation != learnGeneration) {
                    dropWorkerCounts(generation);
                    return;
                }
                learnStatusMessage = STATUS_COMPUTING;
            }
            final int nCollected = workerCounts.size();
            final long t0 = System.nanoTime();
            final HotPixelSet result = new HotPixelSet();
            selectHottestPixels(workerCounts, limit, result);
            final byte[][] mask = use2d ? buildHotPixelArray(result) : null;
            final double ms = (System.nanoTime() - t0) / 1e6;
            synchronized (this) {
                if (generation != learnGeneration) {
                    dropWorkerCounts(generation);
                    return;
                }
                hotPixelSet.clear();
                hotPixelSet.addAll(result);
                if (use2d) {
                    hotPixelArray = mask;
                }
            }
            result.storePrefs(this);
            log.info(String.format("learned %d hot pixels (max %d) from %d distinct (x,y,type) addresses in %.0f ms",
                    result.size(), limit, nCollected, ms));
            synchronized (this) {
                if (generation == learnGeneration) {
                    learnStatusMessage = null;
                }
            }
            dropWorkerCounts(generation);
        } catch (final Throwable caught) {
            log.warning("hot pixel learning failed: " + caught);
            synchronized (this) {
                if (generation == learnGeneration) {
                    learnStatusMessage = null;
                    learnHotPixels = false;
                }
            }
            dropWorkerCounts(generation);
        }
    }

    /** Forget counts for {@code generation}. A newer learn owns the map once its generation is stored. */
    private void dropWorkerCounts(final int generation) {
        if (workerCountsGeneration == generation) {
            workerCounts = null;
            workerCountsGeneration = -1;
        }
    }

    /**
     * Keep up to {@code limit} addresses with the highest counts.
     * One pass with a bounded heap is O(n log k). Addresses that fired only once are not hot.
     */
    private void selectHottestPixels(final CollectedAddresses collected, final int limit, final HotPixelSet dest) {
        if ((limit < 1) || (collected == null) || collected.isEmpty()) {
            return;
        }
        final int cap = Math.min(limit, 1024);
        final PriorityQueue<HotPixel> hottest = new PriorityQueue<>(cap, (a, b) -> Integer.compare(a.count, b.count));
        for (final HotPixel p : collected.values()) {
            if (p.count < 2) {
                continue;
            }
            if (hottest.size() < limit) {
                hottest.add(p);
            } else if (p.count > hottest.peek().count) {
                hottest.poll();
                hottest.add(p);
            }
        }
        for (final HotPixel hp : hottest) {
            dest.add(hp);
            log.finer(String.format("added hot pixel %d,%d, addr=%,d, count=%,d", hp.x, hp.y, hp.address, hp.count));
        }
    }

    private boolean isHotPixel(final BasicEvent e) {
        if (!use2DBooleanArray || (hotPixelArray == null)) {
            return hotPixelSet.contains(e);
        }
        final int type = e.getType();
        if ((type < 0) || (type > 7)) {
            return false;
        }
        return (hotPixelArray[e.x][e.y] & (1 << type)) != 0;
    }

    private void clearHotPixelArray() {
        if (hotPixelArray != null) {
            for (final byte[] ba : hotPixelArray) {
                Arrays.fill(ba, (byte) 0);
            }
        }
    }

    private void fillHotPixelArrayFromHotPixelSet() {
        hotPixelArray = buildHotPixelArray(hotPixelSet);
    }

    private byte[][] buildHotPixelArray(final Iterable<HotPixel> pixels) {
        final int sx = chip.getSizeX();
        final int sy = chip.getSizeY();
        final byte[][] mask = new byte[sx][sy];
        for (final HotPixel hp : pixels) {
            if ((hp.type < 0) || (hp.type > 7) || (hp.x < 0) || (hp.x >= sx) || (hp.y < 0) || (hp.y >= sy)) {
                continue;
            }
            mask[hp.x][hp.y] |= (byte) (1 << hp.type);
        }
        return mask;
    }

    /**
     * @return the showHotPixelsAlpha
     */
    public float getShowHotPixelsAlpha() {
        return showHotPixelsAlpha;
    }

    /**
     * @param showHotPixelsAlpha the showHotPixelsAlpha to set
     */
    public void setShowHotPixelsAlpha(float showHotPixelsAlpha) {
        if (showHotPixelsAlpha > 1) {
            showHotPixelsAlpha = 1;
        }
        this.showHotPixelsAlpha = showHotPixelsAlpha;
    }

    /**
     * @return the showHotPixelsRadius
     */
    public int getShowHotPixelsRadius() {
        return showHotPixelsRadius;
    }

    /**
     * @param showHotPixelsRadius the showHotPixelsRadius to set
     */
    public void setShowHotPixelsRadius(int showHotPixelsRadius) {
        this.showHotPixelsRadius = showHotPixelsRadius;
    }

    /**
     * @return the showHotPixelsNumber
     */
    public boolean isShowHotPixelsNumber() {
        return showHotPixelsNumber;
    }

    /**
     * @param showHotPixelsNumber the showHotPixelsNumber to set
     */
    public void setShowHotPixelsNumber(boolean showHotPixelsNumber) {
        this.showHotPixelsNumber = showHotPixelsNumber;
        putBoolean("showHotPixelsNumber", showHotPixelsNumber);
    }

    /**
     * @return the showHotPixelsNumberYLocation
     */
    public float getShowHotPixelsNumberYLocation() {
        return showHotPixelsNumberYLocation;
    }

    /**
     * @param showHotPixelsNumberYLocation the showHotPixelsNumberYLocation to
     * set
     */
    public void setShowHotPixelsNumberYLocation(float showHotPixelsNumberYLocation) {
        if (showHotPixelsNumberYLocation > 1) {
            showHotPixelsNumberYLocation = 1;
        }
        this.showHotPixelsNumberYLocation = showHotPixelsNumberYLocation;
        putFloat("showHotPixelsNumberYLocation", showHotPixelsNumberYLocation);
    }

    @Override
    public void initializeLastTimesMapForNoiseRate(float noiseRateHz, int lastTimestampUs) {
        // do nothing, HotPixelFilter does not rely on timestamp image
    }

}
