/*
 * Copyright (C) SensorsINI / jAER.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public License
 * as published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 */
package net.sf.jaer.eventprocessing.filter;

import java.awt.Canvas;
import java.awt.Point;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.event.MouseMotionListener;
import java.util.Arrays;
import java.util.Locale;
import java.util.logging.Level;

import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GLAutoDrawable;

import ch.unizh.ini.jaer.chip.retina.DVSTweaks;
import net.sf.jaer.Description;
import net.sf.jaer.DevelopmentStatus;
import net.sf.jaer.Help;
import net.sf.jaer.Preferred;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.PolarityEvent.Polarity;
import net.sf.jaer.event.PolarityEventInterface;
import net.sf.jaer.eventprocessing.CanvasLeftDragClaim;
import net.sf.jaer.eventprocessing.EventFilter;
import net.sf.jaer.eventprocessing.EventFilter2D;
import net.sf.jaer.graphics.FrameAnnotater;
import net.sf.jaer.graphics.MultilineAnnotationTextRenderer;

import java.awt.Color;

/**
 * Measures DVS ON and OFF thresholds from an Edmund Optics reflective
 * gray-scale step chart. Play a recording, press <b>Draw ROI</b>, and drag
 * the rectangle over the vertical step edges. Until then a center box is used.
 * <p>
 * The chart has 15 patches from optical density 0.09 to 1.49 (sold as 0.09 to
 * 1.5) in steps of 0.10, laid out in two progressions (high to low and low to
 * high). Adjacent patches therefore always differ by
 * {@code ΔOD = 0.10}. Optical density is {@code -log10(reflectance)}, so that
 * linear density step is a fixed change of natural log reflectance:
 * {@code ±0.10 * ln(10) ≈ ±0.230} e-folds ({@code +25.9%} / {@code -20.6%}
 * intensity).
 * <p>
 * Pan the chart horizontally so the patch edges stay vertical and each edge
 * crosses the ROI completely. Pause on each gray patch longer than
 * {@code quietGapMs}. Each crossing is one burst. The polarity with the larger
 * count is the step direction (ON = brighter, OFF = darker). With
 * {@code N} ROI pixels and {@code E} events of that polarity,
 * {@code θ = (0.10 * ln 10) * N / E}, which is
 * {@code θ = Δln / (events per pixel)}. The same e-fold and percent formatting
 * as the bias panel is used. When the chip's bias generator implements
 * {@link DVSTweaks}, that panel estimate is drawn next to the measurement.
 */
@Description("<html>Measures ON and OFF contrast thresholds from an Edmund density-step chart "
        + "panned across a center ROI.<br>Compares the result with the bias-panel estimate when the chip has one.")
@Help("""
<html>
<body>
<h2>Edmund density-step threshold</h2>
<p>Hold an Edmund Optics reflective gray-scale step chart in front of the sensor.
The chart has <b>15 density steps from 0.09 to 1.5</b> (exact patch densities
0.09, 0.19, …, 1.49) in <b>two progressions</b>, high-to-low and low-to-high.
Adjacent patches differ by optical density <b>0.10</b>. Density is linear, so
diffuse reflectance changes by a fixed natural log:
<b>+0.230 e-folds (+25.9%)</b> when the edge gets brighter and
<b>−0.230 e-folds (−20.6%)</b> when it gets darker.</p>
<h3>How to measure</h3>
<ol>
<li>Record the pan, then play the file with this filter enabled.</li>
<li>Press <b>Draw ROI</b> and drag a rectangle on the image over the region the
vertical step edges cross. The box should be narrower than one gray patch.
Until you draw, a center box of <code>roiWidth</code> by <code>roiHeight</code> is used.</li>
<li>The chart boundaries between patches must be <b>vertical</b>, and the pan
<b>horizontal</b>. Pause on each gray patch for longer than <code>quietGapMs</code>
so successive edges stay separate.</li>
</ol>
<h3>Box color</h3>
<ul>
<li><b>Yellow</b> — idle. The last <code>quietGapMs</code> of ROI events is background.
A static scene stays yellow, including when a denoiser removes almost every event.</li>
<li><b>Green</b> — an ON edge (the chart is getting brighter) is crossing the box.</li>
<li><b>Red</b> — an OFF edge (the chart is getting darker) is crossing the box.</li>
</ul>
<p>The box leaves yellow only when events in that window exceed the learned noise
by <code>minEvents</code>. Raising <code>minEvents</code> keeps a noisier static scene yellow.
The edge is recorded only after the window has stayed back at that noise rate for
<code>quietGapMs</code>. A one-packet dip does not end it. A touch that never rises
well above <code>minEvents</code> is discarded. While the scene is idle the noise rate
is learned from the ROI and later subtracted from the edge. FINE lines in
<code>jAER-0.log</code> show the window, the excess, and the noise rate.</p>
<p>Each return to the noise rate closes one edge. ON and OFF events inside the box are counted.
After noise subtraction, the <b>larger count</b> is the edge direction. The threshold is</p>
<p><code>θ = 0.230 / (events of that polarity per ROI pixel)</code></p>
<p>in e-folds (natural log). Percent is <code>100 × (e<sup>θ</sup> − 1)</code>, the same
formula as the user-friendly bias panel. OFF is negative. The overlay shows the
median of the recent edges of each polarity.</p>
<p>If this chip's biases implement a threshold estimate
(<code>DVSTweaks</code>, the number on the user-friendly bias panel), that estimate
is drawn next to the measured value, with <code>meas−bias</code>.</p>
<p><b>Clear measurement</b> drops the collected edges. Changing the ROI size does too,
because the pixel count is the denominator. One event per pixel means the threshold
is about one chart step (0.230 e-folds). More events per pixel means a lower threshold.</p>
</body>
</html>
""")
@DevelopmentStatus(DevelopmentStatus.Status.Experimental)
public class ThresholdMeasurementEdmundChart extends EventFilter2D implements FrameAnnotater, MouseListener, MouseMotionListener, CanvasLeftDragClaim {

    /** Number of gray patches on the Edmund reflective step chart. */
    public static final int N_STEPS = 15;
    /** Optical density of the lightest patch. */
    public static final double OD_FIRST = 0.09;
    /** Optical-density increment between adjacent patches. */
    public static final double OD_STEP = 0.10;
    /**
     * Natural-log reflectance change of one edge, {@code OD_STEP * ln(10)}.
     * Positive when the chart moves toward a lighter patch.
     */
    public static final double STEP_LOG_E = OD_STEP * Math.log(10.0);
    /** Recent edges kept for the median of each polarity. */
    public static final int HISTORY = 31;

    private static final int REWIND_US = -1_000_000;

    @Preferred
    private int roiWidth = getInt("roiWidth", 48);
    @Preferred
    private int roiHeight = getInt("roiHeight", 96);
    @Preferred
    private int quietGapMs = getInt("quietGapMs", 100);
    @Preferred
    private int minEvents = getInt("minEvents", 20);
    private float minDominance = getFloat("minDominance", 0.5f);
    private boolean subtractBaseline = getBoolean("subtractBaseline", true);
    private int fontSize = getInt("fontSize", 8);

    private final StepMeasurement measurement = new StepMeasurement();

    private int roiX;
    private int roiY;
    private int roiW;
    private int roiH;

    /** User rectangle from Draw ROI. Overrides the center box while set. */
    private boolean useDrawnRoi = getBoolean("useDrawnRoi", false);
    private int drawnX = getInt("drawnRoiX", 0);
    private int drawnY = getInt("drawnRoiY", 0);
    private int drawnW = getInt("drawnRoiW", 0);
    private int drawnH = getInt("drawnRoiH", 0);
    private volatile boolean drawRoiArmed;
    private boolean roiDragging;
    private Point dragStart;
    private Point dragCurrent;
    private String drawHint;

    public ThresholdMeasurementEdmundChart(AEChip chip) {
        super(chip);
        measurement.setQuietGapUs(quietGapMs * 1000);
        measurement.setMinEvents(minEvents);
        measurement.setMinDominance(minDominance);
        measurement.setSubtractBaseline(subtractBaseline);

        final String roi = "1: ROI", edge = "2: Edge", disp = "3: Display";
        setPropertyTooltip(roi, "roiWidth",
                "Width of the center box, used until you press Draw ROI. Clipped to the chip. Changing it clears the measurement when the center box is active.");
        setPropertyTooltip(roi, "roiHeight",
                "Height of the center box, used until you press Draw ROI. Taller collects more pixels on the same vertical edge. Changing it clears the measurement when the center box is active.");
        setPropertyTooltip("DrawROI",
                "Press, then drag a rectangle on the image (a paused recording is fine). That rectangle replaces the center box and clears the measurement. The button releases when the drag ends.");
        setPropertyTooltip(edge, "quietGapMs",
                "Silence after the last ROI event that closes an edge. Pause on each gray patch longer than this.");
        setPropertyTooltip(edge, "minEvents",
                "Events above the ROI noise, inside one quietGapMs window, required before the box leaves yellow. A static scene stays yellow. Raising this does not recolor an edge that already exceeds it.");
        setPropertyTooltip(edge, "minDominance",
                "Fraction of the burst that the larger polarity must be (0.5 = any majority, 1 = the other polarity must be zero).");
        setPropertyTooltip(edge, "subtractBaseline",
                "Learn the ROI noise rate while the box is yellow and subtract it from each edge. Changing it clears the measurement.");
        setPropertyTooltip(disp, "fontSize", "Overlay font size in chip pixels.");
        setPropertyTooltip("ClearMeasurement", "Forget collected edges and start again.");
    }

    /** Optical density of each of the {@link #N_STEPS} patches, lightest first. */
    public static double[] opticalDensities() {
        double[] od = new double[N_STEPS];
        for (int i = 0; i < N_STEPS; i++) {
            od[i] = OD_FIRST + i * OD_STEP;
        }
        return od;
    }

    /**
     * Signed threshold in e-folds (natural log) from the winning polarity count.
     * {@code |θ| = STEP_LOG_E * roiPixels / dominantCount}.
     */
    public static float thresholdLogE(double dominantCount, int roiPixels, boolean onEdge) {
        if (!(dominantCount > 0) || roiPixels <= 0) {
            return Float.NaN;
        }
        double mag = STEP_LOG_E * roiPixels / dominantCount;
        return onEdge ? (float) mag : (float) -mag;
    }

    /** {@code 100 * (exp(logE) - 1)}, the same conversion as the bias panel. */
    public static float percentFromLogE(float logE) {
        return (float) (100.0 * (Math.exp(logE) - 1.0));
    }

    /** {@code 0.210 e-folds (23.4%)} style text. Non-finite values render as an em dash. */
    public static String formatLogE(float logE) {
        if (!Float.isFinite(logE)) {
            return "\u2014";
        }
        return String.format(Locale.US, "%.3f e-folds (%.1f%%)", logE, percentFromLogE(logE));
    }

    @Override
    synchronized public EventPacket<? extends BasicEvent> filterPacket(EventPacket<? extends BasicEvent> in) {
        if (in == null) {
            return in;
        }
        updateRoi();
        if (roiW < 1 || roiH < 1) {
            return in;
        }
        if (!in.isEmpty()) {
            for (BasicEvent e : in) {
                if (e == null || e.isSpecial()) {
                    continue;
                }
                Boolean on = polarityOn(e);
                boolean inside = on != null && !e.isFilteredOut() && contains(e);
                measurement.onEvent(inside, on != null && on, e.timestamp);
            }
            measurement.noteTime(in.getLastTimestamp());
        }
        return in;
    }

    private static Boolean polarityOn(BasicEvent e) {
        if (e instanceof PolarityEventInterface p) {
            return p.getPolarity() == Polarity.On;
        }
        return null;
    }

    private boolean contains(BasicEvent e) {
        return e.x >= roiX && e.x < roiX + roiW && e.y >= roiY && e.y < roiY + roiH;
    }

    private void updateRoi() {
        int sx = chip.getSizeX();
        int sy = chip.getSizeY();
        if (sx < 1 || sy < 1) {
            roiW = 0;
            roiH = 0;
            return;
        }
        if (useDrawnRoi && drawnW > 0 && drawnH > 0) {
            int x = Math.max(0, Math.min(drawnX, sx - 1));
            int y = Math.max(0, Math.min(drawnY, sy - 1));
            int w = Math.max(1, Math.min(drawnW, sx - x));
            int h = Math.max(1, Math.min(drawnH, sy - y));
            applyLiveRoi(x, y, w, h);
            return;
        }
        int w = Math.min(sx, Math.max(1, roiWidth));
        int h = Math.min(sy, Math.max(1, roiHeight));
        applyLiveRoi((sx - w) / 2, (sy - h) / 2, w, h);
    }

    /** Install the live rectangle. A change of a previous rectangle drops edges, because the pixel count is the denominator. */
    private void applyLiveRoi(int x, int y, int w, int h) {
        boolean changed = x != roiX || y != roiY || w != roiW || h != roiH;
        if (changed && roiW > 0 && roiH > 0 && measurement.edgeCount() > 0) {
            measurement.reset();
        }
        roiX = x;
        roiY = y;
        roiW = w;
        roiH = h;
        measurement.setRoiPixels(Math.max(1, w * h));
    }

    /**
     * Bias-panel ON and OFF estimates, or null when this chip does not compute them.
     * Values are the signed e-fold thresholds from {@link DVSTweaks}.
     */
    private float[] biasThresholds() {
        if (chip == null || !(chip.getBiasgen() instanceof DVSTweaks)) {
            return null;
        }
        DVSTweaks tweaks = (DVSTweaks) chip.getBiasgen();
        try {
            float on = tweaks.getOnThresholdLogE();
            float off = tweaks.getOffThresholdLogE();
            if (!Float.isFinite(on) && !Float.isFinite(off)) {
                return null;
            }
            return new float[]{on, off};
        } catch (RuntimeException ex) {
            log.fine("No bias threshold estimate: " + ex);
            return null;
        }
    }

    @Override
    synchronized public void annotate(GLAutoDrawable drawable) {
        if (drawable == null || !isFilterEnabled()) {
            return;
        }
        updateRoi();
        // Events can stop entirely under a denoiser, so event time never advances.
        // Wall-clock silence still returns the box to yellow and closes the edge.
        measurement.pollWallClock(System.nanoTime(), quietGapMs * 1_000_000L);
        GL2 gl = drawable.getGL().getGL2();
        if (roiW > 0 && roiH > 0) {
            drawRoi(gl);
        }
        drawRubberBand(gl);
        int sy = Math.max(chip.getSizeY(), 1);
        float[] bias = biasThresholds();
        float biasOn = bias == null ? Float.NaN : bias[0];
        float biasOff = bias == null ? Float.NaN : bias[1];
        String where = useDrawnRoi ? "drawn" : "center";
        String text = measurement.overlay(roiW, roiH, biasOn, biasOff, where);
        if (drawRoiArmed) {
            String line = drawHint != null ? drawHint : "Draw ROI: drag a rectangle on the image";
            text = line + "\n" + text;
        } else if (!useDrawnRoi && measurement.edgeCount() == 0) {
            text = "Press Draw ROI, then drag a rectangle on the recording\n" + text;
        }
        MultilineAnnotationTextRenderer.setFontSize((float) fontSize);
        MultilineAnnotationTextRenderer.setColor(Color.WHITE);
        MultilineAnnotationTextRenderer.setXPosition(1);
        MultilineAnnotationTextRenderer.resetToYPositionPixels(sy - 2f);
        MultilineAnnotationTextRenderer.renderMultilineString(text);
    }

    private void drawRoi(GL2 gl) {
        gl.glPushMatrix();
        gl.glLineWidth(2f);
        switch (measurement.boxColorName()) {
            case "green" -> gl.glColor3f(0.2f, 0.95f, 0.25f);
            case "red" -> gl.glColor3f(0.95f, 0.25f, 0.2f);
            default -> gl.glColor3f(1f, 0.85f, 0.1f); // yellow: idle
        }
        gl.glBegin(GL.GL_LINE_LOOP);
        gl.glVertex2f(roiX, roiY);
        gl.glVertex2f(roiX + roiW, roiY);
        gl.glVertex2f(roiX + roiW, roiY + roiH);
        gl.glVertex2f(roiX, roiY + roiH);
        gl.glEnd();
        float cx = roiX + roiW * 0.5f;
        float cy = roiY + roiH * 0.5f;
        gl.glBegin(GL.GL_LINES);
        gl.glVertex2f(cx, roiY);
        gl.glVertex2f(cx, roiY + roiH);
        gl.glVertex2f(roiX, cy);
        gl.glVertex2f(roiX + roiW, cy);
        gl.glEnd();
        gl.glLineWidth(1f);
        gl.glPopMatrix();
    }

    private void drawRubberBand(GL2 gl) {
        if (!drawRoiArmed || !roiDragging || dragStart == null || dragCurrent == null) {
            return;
        }
        int x = Math.min(dragStart.x, dragCurrent.x);
        int y = Math.min(dragStart.y, dragCurrent.y);
        int w = Math.abs(dragStart.x - dragCurrent.x) + 1;
        int h = Math.abs(dragStart.y - dragCurrent.y) + 1;
        gl.glPushMatrix();
        gl.glLineWidth(1f);
        gl.glColor3f(1f, 1f, 1f);
        gl.glBegin(GL.GL_LINE_LOOP);
        gl.glVertex2f(x, y);
        gl.glVertex2f(x + w, y);
        gl.glVertex2f(x + w, y + h);
        gl.glVertex2f(x, y + h);
        gl.glEnd();
        gl.glPopMatrix();
    }

    @Override
    synchronized public void resetFilter() {
        measurement.reset();
    }

    @Override
    synchronized public void initFilter() {
        updateRoi();
        resetFilter();
    }

    /** Drops collected edges. The ROI and detection settings stay. */
    @Preferred
    synchronized public void doClearMeasurement() {
        measurement.reset();
    }

    /**
     * Toggle button "Draw ROI". Stays down until the drag finishes or the user clicks it again.
     * A property change named {@code doToggleOffDrawROI} releases the button.
     */
    @Preferred
    public void doToggleOnDrawROI() {
        drawRoiArmed = true;
        roiDragging = false;
        dragStart = null;
        dragCurrent = null;
        drawHint = null;
        syncMouseListeners();
        repaintCanvas();
    }

    public void doToggleOffDrawROI() {
        drawRoiArmed = false;
        roiDragging = false;
        dragStart = null;
        dragCurrent = null;
        drawHint = null;
        repaintCanvas();
    }

    @Override
    public synchronized void setFilterEnabled(boolean yes) {
        super.setFilterEnabled(yes);
        if (!yes && drawRoiArmed) {
            disarmDrawButton();
        }
        syncMouseListeners();
    }

    @Override
    public void setSelected(boolean yes) {
        super.setSelected(yes);
        syncMouseListeners();
    }

    @Override
    public boolean claimsCanvasLeftDrag() {
        return drawRoiArmed && isFilterEnabled();
    }

    @Override
    public synchronized void mousePressed(MouseEvent e) {
        if (!drawRoiArmed || e.getButton() != MouseEvent.BUTTON1) {
            return;
        }
        Point p = mousePixel(e);
        if (p == null) {
            return;
        }
        dragStart = p;
        dragCurrent = p;
        roiDragging = true;
        drawHint = null;
        repaintCanvas();
    }

    @Override
    public synchronized void mouseDragged(MouseEvent e) {
        if (!drawRoiArmed || !roiDragging) {
            return;
        }
        Point p = mousePixel(e);
        if (p == null) {
            return;
        }
        dragCurrent = p;
        repaintCanvas();
    }

    @Override
    public synchronized void mouseReleased(MouseEvent e) {
        if (!drawRoiArmed || !roiDragging || e.getButton() != MouseEvent.BUTTON1) {
            return;
        }
        Point p = mousePixel(e);
        if (p != null) {
            dragCurrent = p;
        }
        finishDrag();
    }

    @Override
    public void mouseClicked(MouseEvent e) {
    }

    @Override
    public void mouseEntered(MouseEvent e) {
    }

    @Override
    public void mouseExited(MouseEvent e) {
    }

    @Override
    public void mouseMoved(MouseEvent e) {
    }

    private void finishDrag() {
        Point a = dragStart;
        Point b = dragCurrent;
        roiDragging = false;
        dragStart = null;
        dragCurrent = null;
        if (a == null || b == null) {
            drawHint = "Draw ROI: drag a rectangle on the image";
            repaintCanvas();
            return;
        }
        int x = Math.min(a.x, b.x);
        int y = Math.min(a.y, b.y);
        int w = Math.abs(a.x - b.x) + 1;
        int h = Math.abs(a.y - b.y) + 1;
        if (w < 2 || h < 2) {
            drawHint = "Drag a larger rectangle";
            repaintCanvas();
            return;
        }
        boolean changed = !useDrawnRoi || x != drawnX || y != drawnY || w != drawnW || h != drawnH;
        useDrawnRoi = true;
        drawnX = x;
        drawnY = y;
        drawnW = w;
        drawnH = h;
        putBoolean("useDrawnRoi", true);
        putInt("drawnRoiX", x);
        putInt("drawnRoiY", y);
        putInt("drawnRoiW", w);
        putInt("drawnRoiH", h);
        if (changed) {
            measurement.reset();
        }
        updateRoi();
        log.fine(String.format("Drawn ROI x=%d y=%d w=%d h=%d (%d px)", roiX, roiY, roiW, roiH, roiW * roiH));
        disarmDrawButton();
    }

    private void disarmDrawButton() {
        drawRoiArmed = false;
        roiDragging = false;
        dragStart = null;
        dragCurrent = null;
        drawHint = null;
        getSupport().firePropertyChange("doToggleOffDrawROI", Boolean.TRUE, Boolean.FALSE);
        repaintCanvas();
    }

    private Point mousePixel(MouseEvent e) {
        if (chip == null || chip.getCanvas() == null) {
            return null;
        }
        Point p = chip.getCanvas().getPixelFromMouseEvent(e);
        if (p == null || chip.getSizeX() < 1 || chip.getSizeY() < 1) {
            return null;
        }
        return new Point(p);
    }

    private void syncMouseListeners() {
        if (chip == null || chip.getCanvas() == null) {
            return;
        }
        Canvas canvas = chip.getCanvas().getCanvas();
        if (canvas == null) {
            return;
        }
        canvas.removeMouseListener(this);
        canvas.removeMouseMotionListener(this);
        if (isFilterEnabled() && isSelected()) {
            canvas.addMouseListener(this);
            canvas.addMouseMotionListener(this);
        }
    }

    private void repaintCanvas() {
        if (chip != null && chip.getCanvas() != null && chip.getCanvas().getCanvas() != null) {
            chip.getCanvas().getCanvas().repaint();
        }
    }

    public int getRoiWidth() {
        return roiWidth;
    }

    public void setRoiWidth(int roiWidth) {
        int v = Math.max(1, Math.min(4096, roiWidth));
        if (v == this.roiWidth) {
            return;
        }
        this.roiWidth = v;
        putInt("roiWidth", v);
        if (!useDrawnRoi) {
            measurement.reset();
        }
    }

    public int getRoiHeight() {
        return roiHeight;
    }

    public void setRoiHeight(int roiHeight) {
        int v = Math.max(1, Math.min(4096, roiHeight));
        if (v == this.roiHeight) {
            return;
        }
        this.roiHeight = v;
        putInt("roiHeight", v);
        if (!useDrawnRoi) {
            measurement.reset();
        }
    }

    public int getQuietGapMs() {
        return quietGapMs;
    }

    public void setQuietGapMs(int quietGapMs) {
        int v = Math.max(1, Math.min(10_000, quietGapMs));
        this.quietGapMs = v;
        putInt("quietGapMs", v);
        measurement.setQuietGapUs(v * 1000);
    }

    public int getMinEvents() {
        return minEvents;
    }

    public void setMinEvents(int minEvents) {
        int v = Math.max(1, Math.min(1_000_000, minEvents));
        this.minEvents = v;
        putInt("minEvents", v);
        measurement.setMinEvents(v);
    }

    public float getMinDominance() {
        return minDominance;
    }

    public void setMinDominance(float minDominance) {
        float v = Math.max(0.5f, Math.min(1f, minDominance));
        this.minDominance = v;
        putFloat("minDominance", v);
        measurement.setMinDominance(v);
    }

    public boolean isSubtractBaseline() {
        return subtractBaseline;
    }

    public void setSubtractBaseline(boolean subtractBaseline) {
        if (subtractBaseline == this.subtractBaseline) {
            return;
        }
        this.subtractBaseline = subtractBaseline;
        putBoolean("subtractBaseline", subtractBaseline);
        measurement.setSubtractBaseline(subtractBaseline);
        measurement.reset();
    }

    public int getFontSize() {
        return fontSize;
    }

    public void setFontSize(int fontSize) {
        int v = Math.max(4, Math.min(40, fontSize));
        this.fontSize = v;
        putInt("fontSize", v);
    }

    /**
     * Groups ROI events into chart-edge crossings and turns the larger polarity
     * count into an ON or OFF threshold.
     * <p>
     * The box is yellow unless the last {@code quietGap} window is at least
     * {@code minEvents} above the noise rate learned while idle. A single event,
     * or a trickle that never fills that window, does not leave yellow. An open
     * edge is closed by a quiet gap in event time, or by wall-clock silence when
     * a denoiser stops delivering events.
     */
    public static final class StepMeasurement {

        private static final long IDLE_LOG_NS = 1_000_000_000L;

        private int quietGapUs = 100_000;
        private int minEvents = 20;
        private float minDominance = 0.5f;
        private boolean subtractBaseline = true;
        private int roiPixels = 1;

        private boolean timeInit;
        private int lastTs;
        private boolean haveRoiTs;
        private int lastRoiTs;
        private long lastRoiWallNs;

        private boolean baselineKnown;
        private boolean baselineFrozen;
        private float baselineOnPerUs;
        private float baselineOffPerUs;
        private long baselineTrainUs;

        private boolean edgeOpen;
        private int burstStartTs;
        private int burstOn;
        private int burstOff;
        /** Highest window excess seen while this edge is open. */
        private double peakExcess;
        /** Event time when the window first fell back under minEvents. */
        private boolean belowNoise;
        private int belowNoiseTs;

        private int binUs = 12_500;
        private int nBins = 8;
        private int[] onBins = new int[8];
        private int[] offBins = new int[8];
        private int head;
        private int binStartTs;
        private boolean binsReady;

        private final float[] onHist = new float[HISTORY];
        private final float[] offHist = new float[HISTORY];
        private int onFill;
        private int offFill;
        private int onPos;
        private int offPos;
        private int onTotal;
        private int offTotal;

        private boolean inBurst;
        private int liveOn;
        private int liveOff;
        private boolean lastAccepted;
        private boolean lastOnEdge;
        private int lastOn;
        private int lastOff;
        private float lastLogE = Float.NaN;
        private double lastEventsPerPixel;
        private String status = "Pan vertical step edges across the center box";
        private String hint;
        private long lastIdleLogNs;

        public synchronized void setQuietGapUs(int quietGapUs) {
            int v = Math.max(1_000, quietGapUs);
            if (v == this.quietGapUs) {
                return;
            }
            this.quietGapUs = v;
            ensureBins(true);
        }

        public synchronized void setMinEvents(int minEvents) {
            this.minEvents = Math.max(1, minEvents);
        }

        public synchronized void setMinDominance(float minDominance) {
            this.minDominance = Math.max(0.5f, Math.min(1f, minDominance));
        }

        public synchronized void setSubtractBaseline(boolean subtractBaseline) {
            this.subtractBaseline = subtractBaseline;
        }

        public synchronized void setRoiPixels(int roiPixels) {
            this.roiPixels = Math.max(1, roiPixels);
        }

        public synchronized int getRoiPixels() {
            return roiPixels;
        }

        public synchronized void reset() {
            timeInit = false;
            haveRoiTs = false;
            baselineKnown = false;
            baselineFrozen = false;
            baselineOnPerUs = 0;
            baselineOffPerUs = 0;
            baselineTrainUs = 0;
            edgeOpen = false;
            inBurst = false;
            belowNoise = false;
            peakExcess = 0;
            burstOn = 0;
            burstOff = 0;
            liveOn = 0;
            liveOff = 0;
            onFill = offFill = onPos = offPos = onTotal = offTotal = 0;
            lastAccepted = false;
            lastLogE = Float.NaN;
            lastEventsPerPixel = 0;
            lastOn = 0;
            lastOff = 0;
            hint = null;
            binsReady = false;
            clearBinCounts();
            status = "Pan vertical step edges across the center box";
        }

        /** Advance event time without counting an ROI event. Closes a finished edge. */
        public synchronized void noteTime(int timestampUs) {
            advanceClock(timestampUs);
            maybeLogIdle();
        }

        /**
         * If no ROI event has arrived for {@code quietNs} of wall time, close the
         * open edge. Event time does not move when a denoiser drops every event.
         */
        public synchronized void pollWallClock(long nowNs, long quietNs) {
            if (!edgeOpen || lastRoiWallNs == 0 || quietNs <= 0) {
                return;
            }
            if (nowNs - lastRoiWallNs >= quietNs) {
                fine("Edmund edge closed by wall-clock quiet gap (event stream stopped)");
                closeEdge();
            }
        }

        public synchronized void onEvent(boolean inRoi, boolean polarityOn, int timestampUs) {
            boolean closed = advanceClock(timestampUs);
            if (!inRoi) {
                if (!closed && !edgeOpen) {
                    refreshIdleStatus();
                }
                maybeLogIdle();
                return;
            }
            onBins[head]++;
            if (!polarityOn) {
                onBins[head]--;
                offBins[head]++;
            }
            haveRoiTs = true;
            lastRoiTs = timestampUs;
            lastRoiWallNs = System.nanoTime();
            if (edgeOpen) {
                if (polarityOn) {
                    burstOn++;
                } else {
                    burstOff++;
                }
                liveOn = burstOn;
                liveOff = burstOff;
                double excess = windowExcess();
                if (excess > peakExcess) {
                    peakExcess = excess;
                }
                if (baselineFrozen && excess < minEvents) {
                    // A 20 ms playback packet can retire one bin and dip under
                    // minEvents while the step is still crossing. Wait a full
                    // quiet gap of noise before closing, so the whole step is counted.
                    if (!belowNoise) {
                        belowNoise = true;
                        belowNoiseTs = timestampUs;
                    }
                    if (timestampUs - belowNoiseTs >= quietGapUs) {
                        fine("Edmund edge closed, window back to noise");
                        closeEdge();
                    } else {
                        status = crossingStatus();
                    }
                } else if (!baselineFrozen && excess < minEvents / 2.0) {
                    abortOpenEdge();
                    refreshIdleStatus();
                    fine("Edmund edge aborted, excess fell back to noise (yellow)");
                } else {
                    belowNoise = false;
                    status = crossingStatus();
                }
            } else if (windowExcess() >= minEvents) {
                openEdge();
            } else {
                refreshIdleStatus();
            }
            maybeLogIdle();
        }

        /** @return true if this call closed an edge */
        private boolean advanceClock(int timestampUs) {
            ensureBins(false);
            if (!timeInit) {
                timeInit = true;
                lastTs = timestampUs;
                binStartTs = timestampUs;
                binsReady = true;
                return false;
            }
            if (timestampUs - lastTs < REWIND_US) {
                if (edgeOpen) {
                    fine("Edmund edge dropped on timestamp rewind (not recorded)");
                }
                abortOpenEdge();
                clearBinCounts();
                binsReady = true;
                binStartTs = timestampUs;
                baselineOnPerUs = 0;
                baselineOffPerUs = 0;
                baselineTrainUs = 0;
                baselineKnown = false;
                baselineFrozen = false;
                haveRoiTs = false;
                lastTs = timestampUs;
                return false;
            }
            advanceBins(timestampUs);
            boolean closed = false;
            if (edgeOpen && haveRoiTs && timestampUs - lastRoiTs >= quietGapUs) {
                closeEdge();
                closed = true;
            }
            lastTs = timestampUs;
            return closed;
        }

        private void openEdge() {
            edgeOpen = true;
            inBurst = true;
            burstOn = sum(onBins);
            burstOff = sum(offBins);
            burstStartTs = oldestOccupiedStart();
            peakExcess = windowExcess();
            belowNoise = false;
            // Freeze only after the noise rate has been observed for one gap.
            // Before that, a static scene would lock a near-zero rate and stay colored.
            baselineFrozen = subtractBaseline && baselineTrainUs >= quietGapUs;
            liveOn = burstOn;
            liveOff = burstOff;
            status = crossingStatus();
            fine(String.format(Locale.US,
                    "Edmund edge open %s raw ON %d OFF %d excess %.1f noise ON %.1f Hz OFF %.1f Hz frozen %s",
                    burstOn >= burstOff ? "green" : "red",
                    burstOn, burstOff, windowExcess(),
                    baselineOnPerUs * 1e6, baselineOffPerUs * 1e6, baselineFrozen));
        }

        private void abortOpenEdge() {
            edgeOpen = false;
            inBurst = false;
            baselineFrozen = false;
            belowNoise = false;
            peakExcess = 0;
            burstOn = 0;
            burstOff = 0;
        }

        private void closeEdge() {
            int on = burstOn;
            int off = burstOff;
            int start = burstStartTs;
            int end = lastRoiTs;
            edgeOpen = false;
            inBurst = false;
            baselineFrozen = false;
            liveOn = on;
            liveOff = off;
            clearBinCounts();
            binStartTs = end;
            haveRoiTs = false;

            int dur = end - start;
            if (dur < 1) {
                dur = 1;
            }
            double expectedOn = 0;
            double expectedOff = 0;
            double onSig = on;
            double offSig = off;
            if (subtractBaseline && baselineKnown) {
                expectedOn = (double) baselineOnPerUs * dur;
                expectedOff = (double) baselineOffPerUs * dur;
                onSig = Math.max(0, on - expectedOn);
                offSig = Math.max(0, off - expectedOff);
            }
            double sum = onSig + offSig;
            double dom = Math.max(onSig, offSig);
            // A noise touch that just crosses minEvents has a tiny signal spread
            // over the whole ROI, so θ comes out as several e-folds and the
            // baseline can flip its sign. A real step rises well above minEvents.
            boolean weak = peakExcess < 2.0 * minEvents;
            boolean tooSmall = dom < minEvents || !(sum > 0) || weak;
            boolean mixed = !tooSmall && (onSig == offSig || dom / sum < minDominance);
            if (tooSmall || mixed) {
                lastAccepted = false;
                if (weak) {
                    status = String.format(Locale.US, "Ignored weak edge peak %.0f (min %d) (yellow)",
                            peakExcess, minEvents * 2);
                } else if (tooSmall) {
                    status = String.format(Locale.US, "Ignored %d events (min %d) (yellow)", on + off, minEvents);
                } else {
                    status = String.format(Locale.US, "Ignored mixed edge ON %.0f OFF %.0f (yellow)", onSig, offSig);
                }
                fine(String.format(Locale.US,
                        "Edmund edge reject raw ON %d OFF %d expected ON %.1f OFF %.1f signal ON %.1f OFF %.1f — %s",
                        on, off, expectedOn, expectedOff, onSig, offSig, status));
                return;
            }
            boolean onEdge = onSig > offSig;
            float theta = thresholdLogE(dom, roiPixels, onEdge);
            if (!Float.isFinite(theta)) {
                lastAccepted = false;
                status = "Edge count could not be converted (ROI empty)";
                fine("Edmund edge reject: " + status);
                return;
            }
            push(onEdge, theta);
            lastAccepted = true;
            lastOnEdge = onEdge;
            lastOn = on;
            lastOff = off;
            lastLogE = theta;
            lastEventsPerPixel = dom / roiPixels;
            hint = hintFor(lastEventsPerPixel);
            status = String.format(Locale.US, "Last %s  raw %d on / %d off  %.2f ev/pix  %s",
                    onEdge ? "ON" : "OFF", on, off, lastEventsPerPixel, formatLogE(theta));
            fine(String.format(Locale.US,
                    "Edmund edge accept %s raw ON %d OFF %d expected ON %.1f OFF %.1f signal ON %.1f OFF %.1f %s",
                    onEdge ? "ON" : "OFF", on, off, expectedOn, expectedOff, onSig, offSig, formatLogE(theta)));
        }

        private void advanceBins(int ts) {
            if (!binsReady) {
                binsReady = true;
                binStartTs = ts;
                return;
            }
            if (ts < binStartTs) {
                return;
            }
            int guard = 0;
            while (ts - binStartTs >= binUs) {
                if (!baselineFrozen) {
                    updateBaseline(onBins[head], offBins[head], binUs);
                }
                head = (head + 1) % nBins;
                onBins[head] = 0;
                offBins[head] = 0;
                binStartTs += binUs;
                if (++guard > nBins + 1) {
                    int remain = ts - binStartTs;
                    clearBinCounts();
                    if (!baselineFrozen && remain > 0) {
                        updateBaseline(0, 0, remain);
                    }
                    binStartTs = ts;
                    return;
                }
            }
        }

        private void updateBaseline(int on, int off, int durUs) {
            if (!subtractBaseline || durUs <= 0) {
                return;
            }
            double tauUs = Math.max(quietGapUs * 4.0, 200_000.0);
            double alpha = 1.0 - Math.exp(-durUs / tauUs);
            baselineOnPerUs = (float) ((1.0 - alpha) * baselineOnPerUs + alpha * (on / (double) durUs));
            baselineOffPerUs = (float) ((1.0 - alpha) * baselineOffPerUs + alpha * (off / (double) durUs));
            baselineTrainUs += durUs;
            if (baselineTrainUs >= quietGapUs) {
                baselineKnown = true;
            }
        }

        private double windowExcess() {
            int on = sum(onBins);
            int off = sum(offBins);
            double expected = 0;
            if (subtractBaseline && baselineKnown) {
                expected = (baselineOnPerUs + baselineOffPerUs) * (double) windowDurationUs();
            }
            return (on + off) - expected;
        }

        private int windowDurationUs() {
            if (!timeInit) {
                return binUs;
            }
            int span = (nBins - 1) * binUs + Math.max(0, lastTs - binStartTs);
            if (span < binUs) {
                return binUs;
            }
            return Math.min(quietGapUs, span);
        }

        private int oldestOccupiedStart() {
            for (int age = nBins - 1; age >= 0; age--) {
                int idx = Math.floorMod(head - age, nBins);
                if (onBins[idx] + offBins[idx] > 0) {
                    return binStartTs - age * binUs;
                }
            }
            return lastRoiTs;
        }

        private void refreshIdleStatus() {
            liveOn = sum(onBins);
            liveOff = sum(offBins);
            status = String.format(Locale.US,
                    "Idle (yellow)  window ON %d OFF %d  excess %.0f  noise %.0f Hz  minEvents %d",
                    liveOn, liveOff, Math.max(0, windowExcess()),
                    (baselineOnPerUs + baselineOffPerUs) * 1e6, minEvents);
        }

        private String crossingStatus() {
            String color = burstOn >= burstOff ? "green" : "red";
            return String.format(Locale.US, "Crossing (%s)  ON %d  OFF %d", color, burstOn, burstOff);
        }

        private void maybeLogIdle() {
            if (!EventFilter.log.isLoggable(Level.FINE)) {
                return;
            }
            long now = System.nanoTime();
            if (lastIdleLogNs != 0 && now - lastIdleLogNs < IDLE_LOG_NS) {
                return;
            }
            lastIdleLogNs = now;
            fine(String.format(Locale.US,
                    "Edmund ROI %s window ON %d OFF %d excess %.1f noise ON %.1f Hz OFF %.1f Hz trained %d ms minEvents %d",
                    boxColorName(), sum(onBins), sum(offBins), windowExcess(),
                    baselineOnPerUs * 1e6, baselineOffPerUs * 1e6,
                    baselineTrainUs / 1000, minEvents));
        }

        private static void fine(String message) {
            EventFilter.log.fine(message);
        }

        private void ensureBins(boolean force) {
            int gap = Math.max(1_000, quietGapUs);
            int width = Math.max(1_000, gap / 8);
            int n = Math.max(4, (gap + width - 1) / width);
            if (!force && onBins != null && width == binUs && n == nBins) {
                return;
            }
            binUs = width;
            nBins = n;
            onBins = new int[n];
            offBins = new int[n];
            head = 0;
            binsReady = false;
        }

        private void clearBinCounts() {
            if (onBins != null) {
                Arrays.fill(onBins, 0);
                Arrays.fill(offBins, 0);
            }
            head = 0;
        }

        private static int sum(int[] bins) {
            int s = 0;
            for (int v : bins) {
                s += v;
            }
            return s;
        }

        private static String hintFor(double eventsPerPixel) {
            if (eventsPerPixel < 0.5) {
                return "Under 0.5 ev/pix: threshold above one step, or the chart does not cover the ROI";
            }
            if (eventsPerPixel > 6) {
                return "Over 6 ev/pix: edges may have merged; pause longer than quietGapMs";
            }
            return null;
        }

        private void push(boolean onEdge, float theta) {
            if (onEdge) {
                onHist[onPos] = theta;
                onPos = (onPos + 1) % HISTORY;
                if (onFill < HISTORY) {
                    onFill++;
                }
                onTotal++;
            } else {
                offHist[offPos] = theta;
                offPos = (offPos + 1) % HISTORY;
                if (offFill < HISTORY) {
                    offFill++;
                }
                offTotal++;
            }
        }

        public synchronized int edgeCount() {
            return onTotal + offTotal;
        }

        public synchronized int getOnEdgeCount() {
            return onTotal;
        }

        public synchronized int getOffEdgeCount() {
            return offTotal;
        }

        public synchronized float getMedianOnLogE() {
            return median(onHist, onFill, onPos);
        }

        public synchronized float getMedianOffLogE() {
            return median(offHist, offFill, offPos);
        }

        public synchronized boolean isInBurst() {
            return inBurst;
        }

        public synchronized int getLiveOn() {
            return liveOn;
        }

        public synchronized int getLiveOff() {
            return liveOff;
        }

        public synchronized boolean isLastAccepted() {
            return lastAccepted;
        }

        public synchronized boolean isLastOnEdge() {
            return lastOnEdge;
        }

        public synchronized float getLastLogE() {
            return lastLogE;
        }

        public synchronized double getLastEventsPerPixel() {
            return lastEventsPerPixel;
        }

        public synchronized String getStatus() {
            return status;
        }

        /** {@code yellow}, {@code green}, or {@code red}. */
        public synchronized String boxColorName() {
            if (!edgeOpen || windowExcess() < minEvents) {
                return "yellow";
            }
            return burstOn >= burstOff ? "green" : "red";
        }

        static float median(float[] hist, int fill, int pos) {
            if (fill <= 0) {
                return Float.NaN;
            }
            float[] tmp = new float[fill];
            int start = (pos - fill + HISTORY) % HISTORY;
            for (int i = 0; i < fill; i++) {
                tmp[i] = hist[(start + i) % HISTORY];
            }
            Arrays.sort(tmp);
            if ((fill & 1) == 1) {
                return tmp[fill / 2];
            }
            return 0.5f * (tmp[fill / 2 - 1] + tmp[fill / 2]);
        }

        /**
         * Overlay text. {@code biasOn} and {@code biasOff} are the chip estimate in
         * signed e-folds; pass NaN when that polarity has no estimate.
         */
        public synchronized String overlay(int roiW, int roiH, float biasOn, float biasOff) {
            StringBuilder sb = new StringBuilder(512);
            sb.append("Edmund density step\n");
            sb.append(String.format(Locale.US,
                    "step \u0394OD %.2f = ON %s  /  OFF %s\n",
                    OD_STEP, formatLogE((float) STEP_LOG_E), formatLogE((float) -STEP_LOG_E)));
            appendPolarity(sb, "ON", getMedianOnLogE(), onTotal, biasOn);
            appendPolarity(sb, "OFF", getMedianOffLogE(), offTotal, biasOff);
            sb.append("Box: yellow = idle, green = ON edge, red = OFF edge");
            sb.append("  (now ").append(boxColorName()).append(")\n");
            if (lastAccepted) {
                sb.append(String.format(Locale.US, "Last %s  raw %d on / %d off  %.2f ev/pix\n",
                        lastOnEdge ? "ON" : "OFF", lastOn, lastOff, lastEventsPerPixel));
            }
            if (status != null) {
                sb.append(status).append('\n');
            }
            if (hint != null) {
                sb.append(hint).append('\n');
            }
            if (onTotal + offTotal == 0) {
                sb.append("Pause on each gray patch so edges separate\n");
            }
            sb.append(String.format(Locale.US, "ROI %d\u00d7%d px, center", Math.max(0, roiW), Math.max(0, roiH)));
            return sb.toString();
        }

        /**
         * Same overlay with the ROI location word ({@code center} or {@code drawn}).
         */
        public synchronized String overlay(int roiW, int roiH, float biasOn, float biasOff, String where) {
            String text = overlay(roiW, roiH, biasOn, biasOff);
            String place = (where == null || where.isEmpty()) ? "center" : where;
            String centerLine = String.format(Locale.US, "ROI %d\u00d7%d px, center", Math.max(0, roiW), Math.max(0, roiH));
            String placeLine = String.format(Locale.US, "ROI %d\u00d7%d px, %s", Math.max(0, roiW), Math.max(0, roiH), place);
            if (text.endsWith(centerLine)) {
                return text.substring(0, text.length() - centerLine.length()) + placeLine;
            }
            return text;
        }

        private static void appendPolarity(StringBuilder sb, String label, float measured, int n, float bias) {
            String count = n > HISTORY
                    ? String.format(Locale.US, "median of last %d, n=%d", HISTORY, n)
                    : String.format(Locale.US, "n=%d", n);
            String ev = "";
            if (Float.isFinite(measured) && measured != 0f) {
                ev = String.format(Locale.US, "  %.2f ev/pix", Math.abs(STEP_LOG_E / measured));
            }
            sb.append(String.format(Locale.US, "%s measured %s%s  %s", label, formatLogE(measured), ev, count));
            if (Float.isFinite(bias)) {
                sb.append("    bias ").append(formatLogE(bias));
                if (Float.isFinite(measured)) {
                    sb.append(String.format(Locale.US, "    meas-bias %+.3f", measured - bias));
                }
            }
            sb.append('\n');
        }
    }
}
