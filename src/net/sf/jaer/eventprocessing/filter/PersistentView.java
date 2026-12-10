package net.sf.jaer.eventprocessing.filter;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GLAutoDrawable;
import com.jogamp.opengl.fixedfunc.GLMatrixFunc;

import net.sf.jaer.Description;
import net.sf.jaer.DevelopmentStatus;
import net.sf.jaer.Help;
import net.sf.jaer.Preferred;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.OutputEventIterator;
import net.sf.jaer.event.TypedEvent;
import net.sf.jaer.eventprocessing.EventFilter2D;
import net.sf.jaer.eventprocessing.tracking.RectangularClusterTracker;
import net.sf.jaer.graphics.AEChipRenderer;
import net.sf.jaer.graphics.FrameAnnotater;
import net.sf.jaer.util.DrawGL;

/**
 * Keeps a stopped fly visible. The sensor only reports change, so a fly that
 * stops walking or hovering vanishes from the normal view. An enclosed
 * {@link RectangularClusterTracker} follows moving flies and does not draw its
 * own boxes. When a cluster that had been tracking is dropped while its last
 * events are still inside the image, those events are drawn until a tracked
 * fly overlaps that spot again.
 * <p>
 * The held pixels are an annotation. Packets passed to later filters are the
 * original events.
 */
@Description("Holds the last events of a fly that stops, so it stays visible")
@DevelopmentStatus(DevelopmentStatus.Status.Experimental)
@Help("""
<html>
<body>
<h2>PersistentView</h2>
<p>Event cameras go blank where nothing is changing. A fly observed from above
disappears when it stops. PersistentView keeps that last pose on screen.</p>
<p>An enclosed RectangularClusterTracker follows moving flies. Its boxes stay
hidden unless <b>showTrackerAnnotation</b> is checked. When a cluster that had
been tracking is dropped, and the last events are still inside the image,
those pixels are drawn until a visible cluster overlaps them.</p>
<h3>How to use</h3>
<ol>
<li>Enable PersistentView and leave the enclosed tracker enabled.</li>
<li>Set the tracker's <b>clusterSize</b> to about the size of one fly.
Lengthen <b>clusterMassDecayTauUs</b> if holds appear while a fly is still moving.</li>
<li>A stopped fly stays as pixels in the same polarity colors as View → Rendering.
In <b>GrayLevel</b> that is white for ON and black for OFF. In <b>RedGreen</b>
ON is green and OFF is red. In <b>RedBlue</b> ON is light blue and OFF is red.</li>
<li>An optional yellow circle (<b>showOutline</b>) encloses those pixels. Its
radius is the distance from their center to the farthest stored pixel, plus a
small margin. It is not the tracker's cluster size. A tight pose is a small
circle. A larger fly, or a trail still inside <b>captureWindowMs</b>, spreads
the pixels and the circle grows. Uncheck <b>showOutline</b> to hide the circles.</li>
<li>The hold clears when a tracked fly overlaps that spot.
<b>persistenceTauMs</b> of 0 means hold until then. A positive value is a fade
time constant in milliseconds, like a very long fading view for that spot only.</li>
</ol>
<p>Flies that leave through the image border are not held.
<b>captureWindowMs</b> is how much of the recent trail to keep. The filter still
keeps at least <b>minPixels</b> of the newest pixels when the fly was moving slowly.
Later filters and recordings see the original events; the held fly is graphics only.</p>
</body>
</html>
""")
public class PersistentView extends EventFilter2D implements FrameAnnotater {

    /** Events remembered on each live cluster. The hold keeps the newest of these. */
    private static final int RING = 256;

    private final PersistenceTracker tracker;

    private final ArrayList<HeldFly> held = new ArrayList<>();

    /** Last packet timestamp, or {@link Integer#MIN_VALUE} before the first packet. */
    private int lastTimestamp = Integer.MIN_VALUE;

    @Preferred
    private int captureWindowMs = getInt("captureWindowMs", 80);
    @Preferred
    private int persistenceTauMs = getInt("persistenceTauMs", 0);
    private int minPixels = getInt("minPixels", 4);
    private int maxPixels = getInt("maxPixels", 160);
    private int maxHeld = getInt("maxHeld", 8);
    private int edgeMarginPx = getInt("edgeMarginPx", 4);
    @Preferred
    private float pointSize = getFloat("pointSize", 4f);
    @Preferred
    private boolean showOutline = getBoolean("showOutline", true);
    private boolean showTrackerAnnotation = getBoolean("showTrackerAnnotation", false);

    public PersistentView(AEChip chip) {
        super(chip);
        tracker = new PersistenceTracker(chip);
        setEnclosedFilter(tracker);
        tracker.setAnnotationEnabled(showTrackerAnnotation);

        final String hold = "Hold";
        setPropertyTooltip(hold, "captureWindowMs", "Milliseconds of the most recent cluster events to keep when a fly stops. At least minPixels are kept if the fly was slow.");
        setPropertyTooltip(hold, "persistenceTauMs", "Fade time constant in ms for a held fly. 0 holds until a tracked fly overlaps that spot.");
        setPropertyTooltip(hold, "minPixels", "Do not hold a cluster with fewer distinct recent pixels than this");
        setPropertyTooltip(hold, "maxPixels", "Most distinct pixels stored for one held fly");
        setPropertyTooltip(hold, "maxHeld", "Most stopped flies held at once. The oldest hold is dropped past this.");
        setPropertyTooltip(hold, "edgeMarginPx", "Do not hold a fly whose pixels sit within this many pixels of the image border");
        setPropertyTooltip(hold, "doClearHeld", "Remove every held fly");

        final String display = "Display";
        setPropertyTooltip(display, "pointSize", "Screen-pixel size of held events");
        setPropertyTooltip(display, "showOutline", "Optional yellow circle around the stored pixels of each held fly. The radius reaches the farthest of those pixels from their center, plus a small margin, so a compact pose is a small circle and a spread-out trail or larger fly is a bigger one. Uncheck to hide the circles.");
        setPropertyTooltip(display, "showTrackerAnnotation", "Draw the enclosed tracker's cluster boxes. Off while tuning is not needed.");
    }

    @Override
    synchronized public EventPacket<? extends BasicEvent> filterPacket(EventPacket<? extends BasicEvent> in) {
        if (in == null) {
            return in;
        }
        if (in.getSize() == 0) {
            return in;
        }
        int t = in.getLastTimestamp();
        if (lastTimestamp != Integer.MIN_VALUE) {
            int backwards = lastTimestamp - t;
            if (backwards > 100_000) {
                held.clear();
            }
        }
        lastTimestamp = t;
        // Side effect only. A user-enabled tracker output packet is discarded so
        // later filters still see the camera events.
        tracker.filterPacket(in);
        expire(t);
        releaseOverlapped();
        return in;
    }

    @Override
    synchronized public void resetFilter() {
        held.clear();
        lastTimestamp = Integer.MIN_VALUE;
        tracker.resetFilter();
    }

    @Override
    public void initFilter() {
        tracker.initFilter();
    }

    /** Button in the filter panel. */
    synchronized public void doClearHeld() {
        held.clear();
    }

    private void holdStoppedCluster(PersistenceTracker.PersistenceCluster cluster, int pruneTimestamp) {
        if (!cluster.isWasEverVisible()) {
            return;
        }
        int sinceEvent = pruneTimestamp - cluster.getLastEventTimestamp();
        if (sinceEvent < 0) {
            return; // timestamp jumped backwards; rewind clears holds at packet level
        }
        HeldFly fly = cluster.snapshot(captureWindowMs * 1000, minPixels, maxPixels, pruneTimestamp);
        if (fly == null) {
            return;
        }
        if (nearBorder(fly.cx, fly.cy)) {
            return;
        }
        for (int i = 0; i < held.size(); i++) {
            HeldFly existing = held.get(i);
            float dx = existing.cx - fly.cx;
            float dy = existing.cy - fly.cy;
            float reach = Math.max(existing.radius, fly.radius);
            if ((dx * dx) + (dy * dy) <= reach * reach) {
                if (fly.n >= existing.n) {
                    held.set(i, fly);
                }
                return;
            }
        }
        held.add(fly);
        while (held.size() > maxHeld) {
            held.remove(0);
        }
        log.fine(String.format("holding %d pixels at (%.0f, %.0f)", fly.n, fly.cx, fly.cy));
    }

    private boolean nearBorder(float x, float y) {
        int sx = chip.getSizeX();
        int sy = chip.getSizeY();
        if (sx <= 1 || sy <= 1) {
            return false;
        }
        int m = edgeMarginPx;
        return x < m || y < m || x > (sx - 1 - m) || y > (sy - 1 - m);
    }

    private void expire(int t) {
        if (persistenceTauMs <= 0 || held.isEmpty()) {
            return;
        }
        long limitUs = persistenceTauMs * 4000L; // about e^-4
        held.removeIf(fly -> {
            int age = t - fly.frozenAtTimestamp;
            return age >= 0 && age > limitUs;
        });
    }

    /**
     * Drop a hold when some other still-visible cluster overlaps it. The
     * cluster that just died is already gone from {@link RectangularClusterTracker#getClusters()}.
     */
    private void releaseOverlapped() {
        if (held.isEmpty()) {
            return;
        }
        List<RectangularClusterTracker.Cluster> clusters = tracker.getClusters();
        if (clusters.isEmpty()) {
            return;
        }
        held.removeIf(fly -> {
            for (RectangularClusterTracker.Cluster c : clusters) {
                if (!c.isVisible()) {
                    continue;
                }
                float dx = c.getLocation().x - fly.cx;
                float dy = c.getLocation().y - fly.cy;
                float reach = fly.radius + c.getRadius();
                if ((dx * dx) + (dy * dy) <= reach * reach) {
                    return true;
                }
            }
            return false;
        });
    }

    private float holdAlpha(HeldFly fly) {
        if (persistenceTauMs <= 0 || lastTimestamp == Integer.MIN_VALUE) {
            return 1f;
        }
        int age = lastTimestamp - fly.frozenAtTimestamp;
        if (age <= 0) {
            return 1f;
        }
        return (float) Math.exp(-age / (persistenceTauMs * 1000.0));
    }

    /**
     * Polarity colors of the current {@link AEChipRenderer.ColorMode}.
     * GrayLevel is white for ON and black for OFF, matching a brightness step
     * on the gray field. Time and count modes have no per-pixel time or count
     * in the hold, so those stay green ON / red OFF.
     */
    private static void setHoldEventColor(GL2 gl, AEChipRenderer.ColorMode mode, boolean ignorePolarity,
            int type, float alpha) {
        float r;
        float g;
        float b;
        boolean off = type == 0;
        switch (mode) {
            case GrayLevel -> {
                if (ignorePolarity || !off) {
                    r = g = b = 1f;
                } else {
                    r = g = b = 0f;
                }
            }
            case RedBlue -> {
                if (off) {
                    r = 1f;
                    g = 0f;
                    b = 0f;
                } else {
                    r = 0.30f;
                    g = 0.30f;
                    b = 1f;
                }
            }
            case RedGreen, WhiteBackground -> {
                if (off) {
                    r = 1f;
                    g = 0f;
                    b = 0f;
                } else {
                    r = 0f;
                    g = 1f;
                    b = 0f;
                }
            }
            default -> {
                if (off) {
                    r = 1f;
                    g = 0f;
                    b = 0f;
                } else {
                    r = 0f;
                    g = 1f;
                    b = 0f;
                }
            }
        }
        gl.glColor4f(r, g, b, alpha);
    }

    @Override
    synchronized public void annotate(GLAutoDrawable drawable) {
        if (held.isEmpty() || !isFilterEnabled()) {
            return;
        }
        GL2 gl = drawable.getGL().getGL2();
        // DrawGL.drawCircle translates the model-view and leaves it there.
        // Save the incoming matrix so a later outline, the enclosed tracker,
        // and the AEViewer time overlay are not shifted by the held-fly center.
        gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
        gl.glPushMatrix();
        try {
            gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_POINT_BIT | GL2.GL_LINE_BIT | GL2.GL_CURRENT_BIT | GL2.GL_COLOR_BUFFER_BIT);
            try {
                gl.glEnable(GL.GL_BLEND);
                gl.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA);
                gl.glPointSize(pointSize);
                AEChipRenderer.ColorMode colorMode = AEChipRenderer.ColorMode.RedGreen;
                boolean ignorePolarity = false;
                AEChipRenderer renderer = chip.getRenderer();
                if (renderer != null && renderer.getColorMode() != null) {
                    colorMode = renderer.getColorMode();
                    ignorePolarity = renderer.isIgnorePolarityEnabled();
                }
                gl.glBegin(GL.GL_POINTS);
                for (HeldFly fly : held) {
                    float alpha = holdAlpha(fly);
                    if (alpha < 0.03f) {
                        continue;
                    }
                    int n = fly.n;
                    for (int i = 0; i < n; i++) {
                        setHoldEventColor(gl, colorMode, ignorePolarity, fly.type[i], alpha);
                        gl.glVertex2f(fly.x[i] + 0.5f, fly.y[i] + 0.5f);
                    }
                }
                gl.glEnd();

                if (showOutline) {
                    gl.glLineWidth(1.5f);
                    for (HeldFly fly : held) {
                        float alpha = holdAlpha(fly);
                        if (alpha < 0.03f) {
                            continue;
                        }
                        gl.glColor4f(1f, 1f, 0.15f, alpha);
                        gl.glPushMatrix();
                        try {
                            DrawGL.drawCircle(gl, fly.cx, fly.cy, fly.radius, 24);
                        } finally {
                            gl.glPopMatrix();
                        }
                    }
                }
            } finally {
                gl.glPopAttrib();
            }
        } finally {
            gl.glPopMatrix();
        }
    }

    private static final class HeldFly {

        final short[] x;
        final short[] y;
        final byte[] type;
        final int n;
        final float cx;
        final float cy;
        final float radius;
        final int frozenAtTimestamp;

        HeldFly(short[] x, short[] y, byte[] type, int n, float cx, float cy, float radius, int frozenAtTimestamp) {
            this.x = x;
            this.y = y;
            this.type = type;
            this.n = n;
            this.cx = cx;
            this.cy = cy;
            this.radius = radius;
            this.frozenAtTimestamp = frozenAtTimestamp;
        }
    }

    /**
     * Tracker used only to learn where a fly was. Cluster graphics stay off
     * unless {@link PersistentView#setShowTrackerAnnotation} is set.
     */
    private final class PersistenceTracker extends RectangularClusterTracker {

        private int pruneTimestamp;

        PersistenceTracker(AEChip chip) {
            super(chip);
        }

        @Override
        public Cluster createCluster(BasicEvent ev) {
            return new PersistenceCluster(ev);
        }

        @Override
        public Cluster createCluster(Cluster one, Cluster two) {
            return new PersistenceCluster(one, two);
        }

        @Override
        public Cluster createCluster(BasicEvent ev, OutputEventIterator itr) {
            return new PersistenceCluster(ev, itr);
        }

        @Override
        protected void pruneClusters(int t) {
            pruneTimestamp = t;
            super.pruneClusters(t);
        }

        private final class PersistenceCluster extends RectangularClusterTracker.Cluster {

            private final short[] xs = new short[RING];
            private final short[] ys = new short[RING];
            private final byte[] types = new byte[RING];
            private final int[] ts = new int[RING];
            private int n;
            private int write;

            PersistenceCluster(BasicEvent ev) {
                super(ev);
                remember(ev);
            }

            PersistenceCluster(BasicEvent ev, OutputEventIterator itr) {
                super(ev, itr);
                remember(ev);
            }

            PersistenceCluster(Cluster one, Cluster two) {
                super(one, two);
                PersistenceCluster a = one instanceof PersistenceCluster pc ? pc : null;
                PersistenceCluster b = two instanceof PersistenceCluster pc ? pc : null;
                absorbMerged(a, b);
            }

            @Override
            public void addEvent(BasicEvent event) {
                super.addEvent(event);
                remember(event);
            }

            @Override
            protected void onPruning() {
                holdStoppedCluster(this, pruneTimestamp);
            }

            private void remember(BasicEvent ev) {
                int i = write;
                xs[i] = ev.x;
                ys[i] = ev.y;
                types[i] = (ev instanceof TypedEvent te) ? te.type : 0;
                ts[i] = ev.timestamp;
                write = (i + 1) % RING;
                if (n < RING) {
                    n++;
                }
            }

            /**
             * Merge two rings oldest-first. Pushing in time order leaves the
             * newest {@link #RING} events in this cluster.
             */
            private void absorbMerged(PersistenceCluster a, PersistenceCluster b) {
                int ia = 0;
                int ib = 0;
                int na = a == null ? 0 : a.n;
                int nb = b == null ? 0 : b.n;
                while (ia < na || ib < nb) {
                    boolean takeA;
                    if (ib >= nb) {
                        takeA = true;
                    } else if (ia >= na) {
                        takeA = false;
                    } else {
                        int ta = a.ts[a.indexFromOldest(ia)];
                        int tb = b.ts[b.indexFromOldest(ib)];
                        takeA = (tb - ta) >= 0;
                    }
                    if (takeA) {
                        int idx = a.indexFromOldest(ia++);
                        rememberRaw(a.xs[idx], a.ys[idx], a.types[idx], a.ts[idx]);
                    } else {
                        int idx = b.indexFromOldest(ib++);
                        rememberRaw(b.xs[idx], b.ys[idx], b.types[idx], b.ts[idx]);
                    }
                }
            }

            private void rememberRaw(short x, short y, byte type, int t) {
                int i = write;
                xs[i] = x;
                ys[i] = y;
                types[i] = type;
                ts[i] = t;
                write = (i + 1) % RING;
                if (n < RING) {
                    n++;
                }
            }

            private int indexFromOldest(int ageIndex) {
                int start = write - n;
                if (start < 0) {
                    start += RING;
                }
                int idx = start + ageIndex;
                if (idx >= RING) {
                    idx -= RING;
                }
                return idx;
            }

            /**
             * Newest distinct pixels. Keeps walking backward until the capture
             * window is full and at least {@code minKeep} pixels are stored.
             */
            HeldFly snapshot(int windowUs, int minKeep, int maxKeep, int frozenAt) {
                if (n <= 0) {
                    return null;
                }
                int cap = Math.max(1, Math.min(maxKeep, RING));
                if (minKeep > cap) {
                    minKeep = cap;
                }
                if (windowUs < 0) {
                    windowUs = 0;
                }
                short[] ox = new short[cap];
                short[] oy = new short[cap];
                byte[] ot = new byte[cap];
                int kept = 0;
                int lastT = getLastEventTimestamp();
                int w = write;
                int count = n;
                for (int i = 0; i < count && kept < cap; i++) {
                    int idx = w - 1 - i;
                    if (idx < 0) {
                        idx += RING;
                    }
                    int age = lastT - ts[idx];
                    if (age < 0) {
                        continue;
                    }
                    if (kept >= minKeep && age > windowUs) {
                        break;
                    }
                    short px = xs[idx];
                    short py = ys[idx];
                    boolean seen = false;
                    for (int k = 0; k < kept; k++) {
                        if (ox[k] == px && oy[k] == py) {
                            seen = true;
                            break;
                        }
                    }
                    if (seen) {
                        continue;
                    }
                    ox[kept] = px;
                    oy[kept] = py;
                    ot[kept] = types[idx];
                    kept++;
                }
                if (kept < minKeep) {
                    return null;
                }
                short[] x = new short[kept];
                short[] y = new short[kept];
                byte[] type = new byte[kept];
                float sx = 0;
                float sy = 0;
                for (int i = 0; i < kept; i++) {
                    x[i] = ox[i];
                    y[i] = oy[i];
                    type[i] = ot[i];
                    sx += ox[i];
                    sy += oy[i];
                }
                float cx = sx / kept;
                float cy = sy / kept;
                float r2 = 1f;
                for (int i = 0; i < kept; i++) {
                    float dx = ox[i] - cx;
                    float dy = oy[i] - cy;
                    float d2 = (dx * dx) + (dy * dy);
                    if (d2 > r2) {
                        r2 = d2;
                    }
                }
                float radius = (float) Math.sqrt(r2) + 1.5f;
                return new HeldFly(x, y, type, kept, cx, cy, radius, frozenAt);
            }
        }
    }

    public int getCaptureWindowMs() {
        return captureWindowMs;
    }

    public void setCaptureWindowMs(int captureWindowMs) {
        if (captureWindowMs < 1) {
            captureWindowMs = 1;
        } else if (captureWindowMs > 2000) {
            captureWindowMs = 2000;
        }
        int old = this.captureWindowMs;
        this.captureWindowMs = captureWindowMs;
        putInt("captureWindowMs", captureWindowMs);
        getSupport().firePropertyChange("captureWindowMs", old, captureWindowMs);
    }

    public int getMinCaptureWindowMs() {
        return 1;
    }

    public int getMaxCaptureWindowMs() {
        return 2000;
    }

    public int getPersistenceTauMs() {
        return persistenceTauMs;
    }

    public void setPersistenceTauMs(int persistenceTauMs) {
        if (persistenceTauMs < 0) {
            persistenceTauMs = 0;
        } else if (persistenceTauMs > 600_000) {
            persistenceTauMs = 600_000;
        }
        int old = this.persistenceTauMs;
        this.persistenceTauMs = persistenceTauMs;
        putInt("persistenceTauMs", persistenceTauMs);
        getSupport().firePropertyChange("persistenceTauMs", old, persistenceTauMs);
    }

    public int getMinPersistenceTauMs() {
        return 0;
    }

    public int getMaxPersistenceTauMs() {
        return 600_000;
    }

    public int getMinPixels() {
        return minPixels;
    }

    public void setMinPixels(int minPixels) {
        if (minPixels < 1) {
            minPixels = 1;
        } else if (minPixels > 80) {
            minPixels = 80;
        }
        int old = this.minPixels;
        this.minPixels = minPixels;
        putInt("minPixels", minPixels);
        getSupport().firePropertyChange("minPixels", old, minPixels);
    }

    public int getMinMinPixels() {
        return 1;
    }

    public int getMaxMinPixels() {
        return 80;
    }

    public int getMaxPixels() {
        return maxPixels;
    }

    public void setMaxPixels(int maxPixels) {
        if (maxPixels < 4) {
            maxPixels = 4;
        } else if (maxPixels > RING) {
            maxPixels = RING;
        }
        int old = this.maxPixels;
        this.maxPixels = maxPixels;
        putInt("maxPixels", maxPixels);
        getSupport().firePropertyChange("maxPixels", old, maxPixels);
    }

    public int getMinMaxPixels() {
        return 4;
    }

    public int getMaxMaxPixels() {
        return RING;
    }

    public int getMaxHeld() {
        return maxHeld;
    }

    synchronized public void setMaxHeld(int maxHeld) {
        if (maxHeld < 1) {
            maxHeld = 1;
        } else if (maxHeld > 32) {
            maxHeld = 32;
        }
        int old = this.maxHeld;
        this.maxHeld = maxHeld;
        putInt("maxHeld", maxHeld);
        while (held.size() > this.maxHeld) {
            held.remove(0);
        }
        getSupport().firePropertyChange("maxHeld", old, maxHeld);
    }

    public int getMinMaxHeld() {
        return 1;
    }

    public int getMaxMaxHeld() {
        return 32;
    }

    public int getEdgeMarginPx() {
        return edgeMarginPx;
    }

    public void setEdgeMarginPx(int edgeMarginPx) {
        if (edgeMarginPx < 0) {
            edgeMarginPx = 0;
        } else if (edgeMarginPx > 80) {
            edgeMarginPx = 80;
        }
        int old = this.edgeMarginPx;
        this.edgeMarginPx = edgeMarginPx;
        putInt("edgeMarginPx", edgeMarginPx);
        getSupport().firePropertyChange("edgeMarginPx", old, edgeMarginPx);
    }

    public int getMinEdgeMarginPx() {
        return 0;
    }

    public int getMaxEdgeMarginPx() {
        return 80;
    }

    public float getPointSize() {
        return pointSize;
    }

    public void setPointSize(float pointSize) {
        if (pointSize < 1f) {
            pointSize = 1f;
        } else if (pointSize > 16f) {
            pointSize = 16f;
        }
        float old = this.pointSize;
        this.pointSize = pointSize;
        putFloat("pointSize", pointSize);
        getSupport().firePropertyChange("pointSize", old, pointSize);
    }

    public float getMinPointSize() {
        return 1f;
    }

    public float getMaxPointSize() {
        return 16f;
    }

    public boolean isShowOutline() {
        return showOutline;
    }

    public void setShowOutline(boolean showOutline) {
        boolean old = this.showOutline;
        this.showOutline = showOutline;
        putBoolean("showOutline", showOutline);
        getSupport().firePropertyChange("showOutline", old, showOutline);
    }

    public boolean isShowTrackerAnnotation() {
        return showTrackerAnnotation;
    }

    public void setShowTrackerAnnotation(boolean showTrackerAnnotation) {
        boolean old = this.showTrackerAnnotation;
        this.showTrackerAnnotation = showTrackerAnnotation;
        putBoolean("showTrackerAnnotation", showTrackerAnnotation);
        if (tracker != null) {
            tracker.setAnnotationEnabled(showTrackerAnnotation);
        }
        getSupport().firePropertyChange("showTrackerAnnotation", old, showTrackerAnnotation);
    }
}
