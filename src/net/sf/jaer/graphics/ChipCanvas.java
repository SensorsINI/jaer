/*
 * ChipCanvas.java
 *
 * Created on May 2, 2006, 1:53 PM
 *
 * To change this template, choose Tools | Template Manager
 * and open the template in the editor.
 */
package net.sf.jaer.graphics;

import com.jogamp.common.nio.Buffers;
import java.awt.Canvas;
import java.awt.Color;
import java.awt.Font;
import java.awt.Insets;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.InputEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.event.MouseMotionListener;
import java.awt.event.MouseWheelListener;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferStrategy;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Observable;
import java.util.Observer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.prefs.Preferences;

import javax.swing.ButtonGroup;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JRadioButtonMenuItem;

import net.sf.jaer.Welcome;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.chip.Chip2D;
import net.sf.jaer.eventprocessing.CanvasLeftDragClaim;
import net.sf.jaer.eventprocessing.EventFilter;
import net.sf.jaer.eventprocessing.FilterChain;
import net.sf.jaer.hardwareinterface.HardwareInterface;
import net.sf.jaer.util.DrawGL;
import net.sf.jaer.util.NvidiaDriverMismatch;
import net.sf.jaer.util.StartupProfiler;

import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GLAutoDrawable;
import com.jogamp.opengl.GLCapabilities;
import com.jogamp.opengl.GLContext;
import com.jogamp.opengl.GLEventListener;
import com.jogamp.opengl.GLException;
import com.jogamp.opengl.GLProfile;
import com.jogamp.opengl.awt.GLCanvas;
import com.jogamp.opengl.fixedfunc.GLLightingFunc;
import com.jogamp.opengl.fixedfunc.GLMatrixFunc;
import com.jogamp.opengl.glu.GLU;
import com.jogamp.opengl.glu.GLUquadric;
import com.jogamp.opengl.util.awt.TextRenderer;
import com.jogamp.opengl.util.gl2.GLUT;
import eu.seebetter.ini.chips.davis.DavisBaseCamera;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.geom.Point2D;
import java.lang.reflect.Field;
import java.util.logging.Level;
import net.sf.jaer.graphics.AEViewer.PlayMode;

/**
 * Superclass for classes that paint rendered AE data to graphics devices.
 * <p>
 * This is Canvas (AWT component) for rendering retina events. Note this is a
 * heavyweight component and doesn't understand Swing layering. Thus care must
 * be taken to ensure Swing components show over it. This component also uses a
 * page-flipping BufferStrategy to eliminate tearing by flipping pages on
 * monitor refresh.
 * <p>
 * The graphics context is obtained here in the component and its origin is the
 * LL corner. The context is translated to center the rendering in the Canvas.
 * This glCanvas can use OpenGL to render, and it can either actively or
 * passively render.
 * <p>
 * If 3-d event rendering is enabled, the raw events are painted out in
 * space-time, with time axis defined by duration from first to last event in
 * the packet.
 * <p>
 * If 3-d histogramming is enabled, then the image frame from the ChipRenderer
 * is rendered as a 3-d surface that the user can rotate as desired.
 *
 * @author tobi
 */
public class ChipCanvas implements GLEventListener, Observer {

    protected Preferences prefs; // set in constructor to be chip prefs
    /**
     * Default scaling from chip pixel to screen pixels
     */
    protected static final float SCALE_DEFAULT = 4f;
    protected AEViewer aeViewer;
    /**
     * angle in degrees around x axis of 3d display
     */
    protected float anglex;
    /**
     * angle in degrees around y axis of 3d display
     */
    protected float angley;
    private Chip2D chip;
    protected final int colorScale = 255;
    protected GLCanvas glCanvas;
    /** True while {@link #display} is inside OpenGL. Acquisition mode skips a new paint when this is set. */
    private final AtomicBoolean glDisplayActive = new AtomicBoolean();
    protected GLU glu; // instance this if we need glu calls on context
    protected GLUT glut = null;
    protected Logger log = Logger.getLogger("net.sf.jaer");
    private float origin3dx;
    private float origin3dy;
    /**
     * defines the minimum glCanvas size in pixels; used when chip size has not
     * been set to non zero value
     */
    public static final int MIN_DIMENSION = 70;
    /**
     * width and height of pixel array in canvas in screen pixels. these are
     * different than the actual canvas size
     */
    protected int pwidth;

    protected static final Color selectedPixelColor = Color.blue;
    protected GLUquadric selectedQuad;
    /** Reference chip max dimension (Davis346 width) for selected-pixel marker scaling. */
    private static final int SPIKE_MARKER_REF_MAX_SIZE = 346;
    /** TextRenderer atlas size (screen glyph resolution); drawing scale sets chip-pixel size. */
    private static final int SPIKE_MARKER_FONT_ATLAS = 24;
    /** Target text height in chip pixels on Davis346 (matches annotation heuristics). */
    private static final float SPIKE_MARKER_TEXT_CHIP_PX_REF = 8f;
    /** Chip-size scale relative to Davis346; computed once when size is known. */
    private float spikeMarkerScale = 1f;
    /** draw3D scale so text height ≈ {@link #SPIKE_MARKER_TEXT_CHIP_PX_REF} * spikeMarkerScale. */
    private float spikeMarkerTextDrawScale = SPIKE_MARKER_TEXT_CHIP_PX_REF / SPIKE_MARKER_FONT_ATLAS;
    private TextRenderer spikeMarkerTextRenderer = null;
    public BufferStrategy strategy;
    /**
     * the translation of the actual chip drawing area in the glCanvas, in
     * screen pixels
     */
    protected int xt,
            /**
             * the translation of the actual chip drawing area in the glCanvas,
             * in screen pixels
             */
            yt;
    private ChipCanvas.Zoom zoom = createZoom();
    // reused imageOpenGL for OpenGL image grab
    private BufferedImage imageOpenGL;
    // boolean to flag that present opengl display call should write imageOpenGL
    volatile boolean grabNextImageEnabled = false;
    /**
     * border around drawn pixel array in screen pixels
     */
    private int borderSpacePixels;
    /**
     * border in screen pixels when in 3d space-time rendering mode
     */
    protected final int BORDER3D = 70;
    /**
     * Insets of the drawn chip glCanvas in the window in screen (not chip)
     * pixels
     */
    private Insets insets = new Insets(borderSpacePixels, borderSpacePixels, borderSpacePixels, borderSpacePixels),
            insetsZero = new Insets(0, 0, 0, 0);
    private boolean fillsHorizontally = false, fillsVertically = false; // filled in in the reshape method to show how
    // chip fills glCanvas space
    private float ZCLIP = 1;
    private TextRenderer renderer = null;
    /**
     * Pause JOGL while the AEViewer is dragged or resized (NVIDIA SIGSEGV in
     * {@code TextRenderer} {@code glDrawArrays} when the window crosses screens
     * on Linux).
     */
    private static final int WINDOW_GEOMETRY_SETTLE_MS = 250;
    private volatile long suppressGlUntilMs;
    private volatile GraphicsDevice lastGraphicsDevice;
    private javax.swing.Timer windowGeometrySettleTimer;
    /**
     * Welcome overlay lines set by {@link AEViewer#setWelcomeOverlay(String[])}.
     * {@code null} means use {@link Welcome#linesFor(AEViewer)}; empty means do
     * not draw (cleared).
     */
    private volatile String[] welcomeOverlayLines;

    /** USB link overlay after a live camera open (cleared after {@link #USB_LINK_OVERLAY_MS}). */
    private volatile String usbLinkOverlayText;
    private volatile long usbLinkOverlayUntilMs;
    public static final long USB_LINK_OVERLAY_MS = 3_000L;

    private Point mdStPt = null; // start point of drag in screen coordinates
    private Vec drStPx = null; // start point of drag in px, arb origin
    private Point origin3dMouseDragStartPoint = new Point(0, 0);
    /** While true, 3D display methods may render axes only (no events) during drag. */
    private boolean interactionPreview3d = false;
    /**
     * After this idle time (ms) during a 3D mouse drag, events and labels are
     * drawn again. Restarted on every drag motion. Increase if full frames
     * stutter while rotating; decrease for snappier preview.
     */
    public static final int INTERACTION_PREVIEW_PAUSE_MS = 150;
    private javax.swing.Timer interactionPreview3dPauseTimer;

    /**
     * Flag to disable annotation for methods such as data file preview in file
     * choosers
     */
    protected boolean annotationEnabled = true;

    /**
     * Optional GLCanvas to reuse for the next {@link #ChipCanvas(Chip2D)} on this
     * thread. Avoids constructing a second JOGL canvas during AEChip switch
     * (Intel Arc crashes in {@code SetPixelFormat} if a second canvas is created).
     */
    private static final ThreadLocal<GLCanvas> GL_CANVAS_TO_ADOPT = new ThreadLocal<>();

    /**
     * Supply a GLCanvas for the next ChipCanvas constructed on this thread.
     * Cleared automatically when consumed (or pass null to clear).
     */
    public static void setGlCanvasToAdopt(final GLCanvas canvas) {
        if (canvas == null) {
            GL_CANVAS_TO_ADOPT.remove();
        } else {
            GL_CANVAS_TO_ADOPT.set(canvas);
        }
    }

    /**
     * When true, {@link ChipCanvas} skips creating a {@code GLCanvas}. Used by
     * file-dialog preview to instantiate a matching {@link AEChip} without a
     * second OpenGL context (Intel Arc {@code SetPixelFormat} crash).
     */
    private static final ThreadLocal<Boolean> PREVIEW_HEADLESS = new ThreadLocal<>();

    public static void beginPreviewHeadless() {
        PREVIEW_HEADLESS.set(Boolean.TRUE);
        Chip2D.beginPreviewHeadlessConstruction();
    }

    public static void endPreviewHeadless() {
        PREVIEW_HEADLESS.remove();
        Chip2D.endPreviewHeadlessConstruction();
    }

    public static boolean isPreviewHeadless() {
        return Boolean.TRUE.equals(PREVIEW_HEADLESS.get());
    }

    /**
     * Creates a new instance of ChipCanvas
     */
    public ChipCanvas(final Chip2D chip) {
        this.chip = chip;
        this.prefs = chip.getPrefs();
        setBorderSpacePixels(prefs.getInt("borderSpacePixels", 20));
        anglex = prefs.getFloat("ChipCanvas.anglex", 5);
        angley = prefs.getFloat("ChipCanvas.angley", 10);
        origin3dx = prefs.getInt("ChipCanvas.origin3dx", 0);
        origin3dy = prefs.getInt("ChipCanvas.origin3dy", 0);
        pwidth = prefs.getInt("ChipCanvas.pwidth", 512);
        updateSpikeMarkerScale();

        if (isPreviewHeadless()) {
            glCanvas = null;
            chip.addObserver(this);
            return;
        }

        final boolean reusedGlCanvas;
        // make the glCanvas (or reuse one from AEChip switch — never create a second)
        try {
            final GLCanvas adopt = GL_CANVAS_TO_ADOPT.get();
            GL_CANVAS_TO_ADOPT.remove();
            if (adopt != null) {
                reusedGlCanvas = true;
                log.info("Reusing existing GLCanvas for " + chip.getName()
                        + " (avoids second OpenGL SetPixelFormat on this GPU)");
                glCanvas = adopt;
                glCanvas.setAutoSwapBufferMode(true);
            } else {
                reusedGlCanvas = false;
                // Do not construct ChipCanvas from file-dialog preview (ChipDataFilePreview): a
                // second GLCanvas crashes Intel Arc (igxelpgicd64.dll) in SetPixelFormat or in
                // TextRenderer glDrawArrays while the welcome overlay paints.
//            final GLProfile glp = GLProfile.getMaxProgrammable(true);//GLProfile.getDefault(); //getGL2ES1(); // getMaxProgrammable(true);// FixedFunc(true);
//            final GLProfile glp = GLProfile.getGL2ES1(); // getMaxProgrammable(true);// FixedFunc(true);
//            final GLProfile glp = GLProfile.get(GLProfile.GL2); // getMaxProgrammable(true);// FixedFunc(true);
//            final GLProfile glp = GLProfile.get(GLProfile.GL3bc); // getMaxProgrammable(true);// FixedFunc(true);
            log.info("""
                     Getting GLProfile with GLProfile.getDefault()
                      If this throws access violation outside the JVM (atio6axx.dll / igxelpgicd64.dll), it may be your GPU driver.
                      If you are running dual display on laptop, try starting with only main laptop display.
                      Try to enable use of discrete Nvidia GPU.""");
            StartupProfiler.mark("ChipCanvas GLProfile.getDefault start");
            final GLProfile glp = GLProfile.getDefault();
            StartupProfiler.mark("ChipCanvas GLProfile.getDefault end");
//            final GLProfile glp = GLProfile.get(GLProfile.GL2ES2);
            final GLCapabilities caps = new GLCapabilities(glp);
            caps.setDoubleBuffered(true);
            StartupProfiler.mark("ChipCanvas new GLCanvas start");
            glCanvas = new SleepSafeGLCanvas(caps);
            StartupProfiler.mark("ChipCanvas new GLCanvas end");
            glCanvas.setAutoSwapBufferMode(true);
            }

            if (glCanvas == null) {
                // Failed to init OpenGL, exit system!
                System.exit(1);
            }

            /*
             * got following under VirtualBox Ubuntu guest running on tobi's W510 Win7x64SP1 machine
             * INFO: OpenGL implementation is: com.sun.opengl.impl.GLImpl
             * GL_VENDOR: Humper
             * GL_RENDERER: Chromium
             * GL_VERSION: 2.1 Chromium 1.9
             * OpenGL Warning: No pincher, please call crStateSetCurrentPointers() in your SPU
             */
        } catch (final GLException e) {
            // apt upgraded userspace NVIDIA libraries while the old kernel module
            // is still loaded. GLXCreateNewContext fails until reboot.
            final NvidiaDriverMismatch.Mismatch nvidia = NvidiaDriverMismatch.detect();
            if (nvidia != null) {
                NvidiaDriverMismatch.showRebootDialogAndExit(nvidia);
            }
            throw e;
        } catch (final UnsatisfiedLinkError e) {
            e.printStackTrace();
            System.err.println("java.libary.path=" + System.getProperty("java.library.path"));
            System.err.println("user.dir=" + System.getProperty("user.dir"));
            System.exit(1);
            return;
        }
        try {
            glut = new GLUT();
            glu = new GLU();
        } catch (final NoClassDefFoundError err) {
            log.warning("Could not construct GLUT object as the OpenGL utilities helper. There is some problem with your JOGL libraries."
                    + "It could be that you are trying to run a 64-bit JVM under linux. Try using a 32-bit Java Virtual Machine (JVM) instead, because"
                    + "the jAER JOGL native libraries are built for 32-bit JVMs.");
            throw err;
        }
        glCanvas.setLocale(Locale.US); // to avoid problems with other language support in JOGL
        glCanvas.setVisible(true);
        // will always getString invalid operation here
        // checkGLError(glCanvas.getGL(),glu,"before add event listener");
        // add us as listeners for the glCanvas. then when the display wants to redraw display() will be called. or we can
        // call glCanvas.display();
        glCanvas.addGLEventListener(this);
        if (!reusedGlCanvas) {
            glCanvas.setSize(200, 200); // set a size explicitly here
        }
        initComponents();
        chip.addObserver(this);

        // if this glCanvas was constructed from a chip, then fill the display methods from that chip's ChipCanvas, if it
        // exists and has them
        if (displayMethods.isEmpty() && (chip.getCanvas() != null) && (chip.getCanvas().getDisplayMethod() != null)) {
            displayMethods.add(chip.getCanvas().getDisplayMethod());
        }

        if (glCanvas != null) {
            log.info("GLCanvas=" + glCanvas.toString());
            if (glCanvas.getContext() != null) {
                log.fine("GLCanvas has GLContext=" + glCanvas.getContext().toString());
            }
        }

        glCanvas.setFocusable(true);
        // for debugging bug where context was grabbed by getMousePoint and not released
//                glCanvas.addFocusListener(new FocusListener() {
//
//                    @Override
//                    public void focusGained(FocusEvent e) {
//                        log.info("focus gained");
//
//                    }
//
//                    @Override
//                    public void focusLost(FocusEvent e) {
//                        log.info("focus lost");
//                    }
//                });
    }

    /**
     * call this method so that next open gl rendering by
     * display(GLAutoDrawable) writes imageOpenGL
     */
    public void grabNextImage() {
        grabNextImageEnabled = true;
    } // here are methods for toggling display method and building menu for AEViewer

    private final JMenu displayMethodMenu = new JMenu("Display method");
    private final ButtonGroup menuButtonGroup = new ButtonGroup();

    public JMenu getDisplayMethodMenu() {
        return displayMethodMenu;
    }

    /**
     * the list of display methods for this glCanvas
     */
    private ArrayList<DisplayMethod> displayMethods = new ArrayList<DisplayMethod>();

    /**
     * adds a display method to this glCanvas
     *
     * @param m the method
     */
    public void addDisplayMethod(final DisplayMethod m) {
        if (getDisplayMethods().contains(m)) {
            return;
        }
        getDisplayMethods().add(m);
        displayMethodMenu.getPopupMenu().setLightWeightPopupEnabled(false); // glCanvas is heavyweight so we need this to
        // make menu popup show
        final JRadioButtonMenuItem mi = new JRadioButtonMenuItem(m.getDescription());
        m.setMenuItem(mi);
        mi.setActionCommand(m.getDescription());
        mi.putClientProperty("displayMethod", m); // add display method as client property
        mi.addActionListener(new ActionListener() {

            @Override
            public void actionPerformed(final ActionEvent e) {
                final DisplayMethod m = (DisplayMethod) (((JComponent) e.getSource())
                        .getClientProperty("displayMethod"));
                if (chip != null) {
                    chip.setPreferredDisplayMethod(m.getClass()); // only set preference on user selection via GUI
                }
                setDisplayMethod(m);
            }
        });
        displayMethodMenu.add(mi);
        menuButtonGroup.add(mi);
        // if there is no default method yet, set one to be sure that a method is set, to avoid null pointer exceptions
        if (displayMethod == null) {
            setDisplayMethod(m);
        }
    }

    /**
     * Removes a DisplayMethod for this ChipCanvas
     *
     * @param m the method. If null or not in list, warning is logged.
     */
    public void removeDisplayMethod(final DisplayMethod m) {
        if ((m == null) || !getDisplayMethods().contains(m)) {
            log.warning("Cannot remove DisplayMethod " + m + ": no such DisplayMethod " + m
                    + " in the getDisplayMethods() list");
            return;
        }
        displayMethods.remove(m);
        displayMethodMenu.remove(m.getMenuItem());
    }

    protected DisplayMethod displayMethod;

    /**
     * returns the current display method
     *
     * @return the current display method
     */
    public DisplayMethod getDisplayMethod() {
        return displayMethod;
    }

    /**
     * cycle to the next display method
     */
    public void cycleDisplayMethod() {
        if (getDisplayMethods().isEmpty()) {
            return;
        }
        int idx = indexOfCurrentDisplayMethod();
        idx = (idx + 1) % getDisplayMethods().size();
        setDisplayMethod(idx);
    }

    /**
     * Index of the active display method in {@link #getDisplayMethods()}.
     * Matches by reference first, then by class (startup may use a duplicate
     * instance from {@link net.sf.jaer.chip.Chip2D#getPreferredDisplayMethod()}).
     */
    private int indexOfCurrentDisplayMethod() {
        final DisplayMethod current = getDisplayMethod();
        if (current == null) {
            return 0;
        }
        int i = 0;
        for (DisplayMethod m : getDisplayMethods()) {
            if (m == current) {
                return i;
            }
            i++;
        }
        i = 0;
        for (DisplayMethod m : getDisplayMethods()) {
            if (m.getClass().equals(current.getClass())) {
                return i;
            }
            i++;
        }
        return 0;
    }

    /**
     * sets the display method
     *
     * @param m the method to use
     */
    public void setDisplayMethod(final DisplayMethod m) {
        // System.out.println("set display method="+m);
        // Thread.currentThread().dumpStack();

        if ((displayMethod != null) && (m != null) && (m != displayMethod)) {
            displayMethod.onDeregistration();
        }
        displayMethod = m;
        if (m != null) {
            if (m.getMenuItem() == null) {
                // TODO comes here when preferred display method is constructed, which is not yet assigned a menu item
                // like the others
                // which are constructed by default
//                log.info("no menu item for display method " + m
//                        + " cannot set it as the selected display method in the menu");
            } else {
                // log.info("setting display method to " + m.getDescription());
                m.getMenuItem().setSelected(true);
            }
            m.onRegistration();
        }
        repaint();
    }

    /**
     * sets the display method using the menu name
     *
     * @param description the name, fully qualified class name or simple class
     * name; only the last part is used, after the final ".".
     */
    public void setDisplayMethod(final String description) {
        for (final DisplayMethod method : getDisplayMethods()) {
            String s = description;
            final int indDot = s.lastIndexOf('.');
            final int indDollar = s.lastIndexOf('$');
            String sDot = s.substring(indDot + 1);
            String sDollar = s.substring(indDollar + 1);
            if (method.getDescription().equals(sDot) || method.getDescription().equalsIgnoreCase(sDollar)) {
                // log.info("setting display method=" + m);
                setDisplayMethod(method);
                return;
            }
        }
        final StringBuilder sb = new StringBuilder("couldn't set display method to " + description
                + ", not in list of methods which are as follows:\n");
        for (final DisplayMethod method : getDisplayMethods()) {
            sb.append(method.getDescription() + "\n");
        }
        log.warning(sb.toString());
    }

    /**
     * sets the current display method to a particular item
     *
     * @param index the index of the method in the list of methods
     */
    protected void setDisplayMethod(final int index) {
        setDisplayMethod(getDisplayMethods().get(index));
    }

    /**
     * OpenGL calls this when it wants to redraw, and we call it when we
     * actively render.
     *
     * @param drawable the surface from which we can get the context with getGL
     * @see net.sf.jaer.graphics.DisplayMethod#setupGL which sets up GL context
     * for display methods
     */
    public boolean isGlDisplayActive() {
        return glDisplayActive.get();
    }

    @Override
    public void display(final GLAutoDrawable drawable) {
        if (skipGlBecauseWindowGeometry()) {
            return;
        }
        if (!glDisplayActive.compareAndSet(false, true)) {
            return;
        }
        try {
        final GL2 gl = drawable.getGL().getGL2();
        gl.glViewport(0, 0, drawable.getSurfaceWidth(), drawable.getSurfaceHeight());
        resetFixedFunctionState(gl);

        checkGLError(gl, glu, "start of display");

        gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
        gl.glLoadIdentity();
        // log.info("display");

        checkGLError(gl, glu, "before setting projection");
        // gl.glPushMatrix(); // don't push so that mouse selection has correct matrices

        getZoom().applyProjection(gl);
        checkGLError(gl, glu, "after setting projection, before displayMethod");
        if (shouldSkipChipDisplay()) {
            // Blank canvas only: do not run DisplayMethod (APS pixmap, DVS texture,
            // IMU overlay, frame markers) or filter annotations. Overlay names the
            // filter that requested the skip.
            gl.glClearColor(0.0f, 0.0f, 0.0f, 1.0f);
            gl.glClear(GL.GL_COLOR_BUFFER_BIT | GL.GL_DEPTH_BUFFER_BIT);
        } else {
            final DisplayMethod m = getDisplayMethod();
            if (m == null) {
                log.warning("null display method for chip " + getChip());
            } else {
                gl.glClear(GL.GL_COLOR_BUFFER_BIT | GL.GL_DEPTH_BUFFER_BIT);
                gl.glClearColor(0.0f, 0.0f, 0.0f, 0.0f);
                try {
                    m.display(drawable);
                } catch (ArrayIndexOutOfBoundsException e) {
                    // ViewLoop renderer and GL display both iterate chip.getLastData();
                    // a shared iterator cursor used to walk off EventPacket.elementData (issue 60).
                    log.log(Level.WARNING, "DisplayMethod.display ArrayIndexOutOfBoundsException: {0}", e.toString());
                }
            }
            checkGLError(gl, glu, "after DisplayMethod.display()");
            showSpike(gl);
            try {
                annotate(drawable);
            } catch (OutOfMemoryError e) {
                net.sf.jaer.util.MemoryDiagnostics.logOomContext(log, "OutOfMemoryError during FrameAnnotator annotations:", e);
                throw e;
            }
            checkGLError(gl, glu, "after FrameAnnotator (EventFilter) annotations");
        }
        drawAcquisitionOverlayIfNeeded(drawable);
        drawRecordingOverlayIfNeeded(drawable);
        drawBackwardsPlaybackOverlayIfNeeded(drawable);
        drawFrozenTimestampOverlayIfNeeded(drawable);
        drawRemoteOutputOverlaysIfNeeded(drawable);
        drawSliderSeekTimeOverlayIfNeeded(drawable);
        drawSkipChipRenderingOverlayIfNeeded(drawable);
        drawWelcomeOverlayIfNeeded(drawable);
        drawUsbLinkOverlayIfNeeded(drawable);
        gl.glFlush();
        // gl.glPopMatrix();
        checkGLError(gl, glu, "after display");
        // glCanvas.swapBuffers(); // don't use, very slow and autoswapbuffers is set
        // zoom.drawZoomBox(gl);
        if (grabNextImageEnabled) {
            grabImage(drawable);
            grabNextImageEnabled = false;
        }
        } finally {
            glDisplayActive.set(false);
        }
    }

    float[] rgbVec = new float[3];

    /** Semi-transparent red for the Recording overlay. */
    private static final Color RECORDING_OVERLAY_COLOR = new Color(1f, 0.12f, 0.12f, 0.55f);
    /** Minimum on-screen height of the recording title, in AWT pixels. */
    private static final float RECORDING_TITLE_MIN_SCREEN_PX = 20f;
    /** Minimum on-screen height of recording detail lines, in AWT pixels. */
    private static final float RECORDING_DETAIL_MIN_SCREEN_PX = 16f;
    /** Solid red for the frozen-timestamp warning. */
    private static final Color FROZEN_TIMESTAMP_OVERLAY_COLOR = new Color(1f, 0.05f, 0.05f, 1f);
    /** Blink period while timestamps stay frozen: on, then off. */
    private static final int FROZEN_TIMESTAMP_OVERLAY_PERIOD_MS = 1600;
    private static final int FROZEN_TIMESTAMP_OVERLAY_ON_MS = 1000;

    /**
     * Pale blue matching {@link PlaybackPositionSlider} rate fill
     * ({@code 30,110,200}), for the press-slide time overlay.
     */
    private static final Color SLIDER_SEEK_OVERLAY_COLOR = new Color(0.55f, 0.80f, 1f);

    /**
     * Acquisition mode label just under the chip, left aligned, white with a
     * drop shadow. Hidden unless the filter preference is on; that same flag
     * gates the rate samples.
     */
    private void drawAcquisitionOverlayIfNeeded(final GLAutoDrawable drawable) {
        if (!(chip instanceof AEChip)) {
            return;
        }
        FilterChain chain = ((AEChip) chip).getFilterChain();
        if (chain == null
                || chain.getProcessingMode() != FilterChain.ProcessingMode.ACQUISITION
                || !chain.isShowAcquisitionCycleOverlay()) {
            return;
        }
        String line = chain.acquisitionOverlayText();
        if (line == null || line.isEmpty()) {
            return;
        }
        GL2 gl = drawable.getGL().getGL2();
        float fontsize = overlayFontSize(6f);
        fontsize = DrawGL.fontSizeToFitWidth(fontsize, new String[]{line}, Math.max(8f, chip.getSizeX() * 0.95f));
        float x = 0f;
        float y = -DrawGL.lineHeight(fontsize) * 1.15f;
        beginHudChipScale(gl, x, 0f);
        DrawGL.drawStringDropShadow(fontsize, x, y, 0f, Color.white, line);
        endHudChipScale(gl);
    }

    /**
     * Overlay while recording: transparent red {@code Recording}, Apply Filters
     * flag ({@link AEViewer#isRecordFilteredEventsEnabled()}), elapsed
     * compact duration (e.g. {@code 1m37s}) and approximate file size, plus total
     * and remaining when a recording time limit is set, free disk space (refreshed
     * about every 5 s), and ARS skip state. Gated by {@link AEViewer#isShowRecordingOverlay()}.
     */
    private void drawRecordingOverlayIfNeeded(final GLAutoDrawable drawable) {
        if (!(chip instanceof AEChip)) {
            return;
        }
        AEChip aeChip = (AEChip) chip;
        AEViewer viewer = aeChip.getAeViewer();
        if (viewer == null) {
            viewer = aeViewer;
        }
        if (viewer == null || !viewer.isShowRecordingOverlay() || !viewer.isRecordingEnabled()) {
            return;
        }
        String recordingLine = viewer.isRecordingPaused() ? "Recording paused" : "Recording";
        boolean applyFilters = viewer.isRecordFilteredEventsEnabled();
        String applyFiltersLine = applyFilters ? "Apply filters: ON" : "Apply filters: OFF";
        String limitText = viewer.getRecordingTimeLimitOverlayText();
        String[] limitLines = (limitText == null || limitText.isEmpty()) ? new String[0] : limitText.split("\n");
        try {
            GL2 gl = drawable.getGL().getGL2();
            float maxW = chip.getSizeX() * 0.70f;
            // Title ("Recording") and details (elapsed, VCR, disk, ARS) are two
            // sizes: details start at 75% of the title, then both shrink independently
            // so the longest line of that group still fits in 70% of chip width.
            // JOGL then multiplies by the surface scale (1 on X11), so lift each
            // size to an AWT-pixel floor and let a long line shrink to 92% of
            // the unzoomed clip. Detail never exceeds the title.
            float fontsize = overlayFontSize(7);
            fontsize = DrawGL.fontSizeToFitWidth(fontsize, new String[]{recordingLine}, maxW);
            fontsize = raiseRecordingFontToScreenFloor(fontsize, RECORDING_TITLE_MIN_SCREEN_PX,
                    new String[]{recordingLine});
            float limitFontsize = Math.max(DrawGL.MIN_FONT_SIZE, fontsize * 0.75f);
            String[] detailLines = new String[1 + limitLines.length];
            detailLines[0] = applyFiltersLine;
            System.arraycopy(limitLines, 0, detailLines, 1, limitLines.length);
            limitFontsize = DrawGL.fontSizeToFitWidth(limitFontsize, detailLines, maxW);
            limitFontsize = raiseRecordingFontToScreenFloor(limitFontsize, RECORDING_DETAIL_MIN_SCREEN_PX,
                    detailLines);
            if (limitFontsize > fontsize) {
                limitFontsize = fontsize;
            }
            // Title→first detail uses title size; later rows use the smaller detail size.
            float lineSpace = fontsize * 1.6f;
            float detailLineSpace = limitFontsize * 1.6f;
            float xpos = getViewportCenterX();
            float y = getViewportYAtFraction(0.92f);
            beginHudChipScale(gl, xpos, y);
            DrawGL.drawString(fontsize, xpos, y, .5f, RECORDING_OVERLAY_COLOR, recordingLine);
            y -= lineSpace;
            if (viewer.isLiveTimeshiftView()) {
                DrawGL.drawStringDropShadow(limitFontsize, xpos, y, .5f, Color.cyan, "Timeshift");
                y -= detailLineSpace;
            }
            DrawGL.drawStringDropShadow(limitFontsize, xpos, y, .5f,
                    applyFilters ? Color.yellow : Color.lightGray, applyFiltersLine);
            y -= detailLineSpace;
            for (String line : limitLines) {
                DrawGL.drawStringDropShadow(limitFontsize, xpos, y, .5f, Color.yellow, line);
                y -= detailLineSpace;
            }
            endHudChipScale(gl);
        } catch (GLException e) {
            log.log(Level.FINE, "recording overlay: {0}", e.toString());
        }
    }

    /**
     * Chip-pixel font whose drawn height is {@code minScreenPx} AWT pixels.
     * Drawn height is {@code chipFont * surfaceScale * unzoomedScale}. A
     * surface scale outside {@code [0.25, 8]} is treated as 1. An unzoomed
     * scale below {@code 1e-3} is treated as 1.
     */
    private static float chipFontForMinScreenPixels(float minScreenPx, float surfaceScale, float unzoomedScale) {
        float surface = (surfaceScale >= 0.25f && surfaceScale <= 8f) ? surfaceScale : 1f;
        float view = unzoomedScale < 1e-3f ? 1f : unzoomedScale;
        return minScreenPx / (surface * view);
    }

    /**
     * Lift a recording-overlay font to at least {@code minScreenPx} AWT pixels
     * on the unzoomed view. A size already that tall is returned unchanged.
     * A raised size is then fit to 92% of the unzoomed clip; a line that does
     * not fit may shrink.
     */
    private float raiseRecordingFontToScreenFloor(float fontSize, float minScreenPx, String[] lines) {
        Zoom.ClipArea clip = getClipArea();
        float view = clip != null ? clip.getUnzoomedScale() : 0f;
        if (view < 1e-3f) {
            view = getScale();
        }
        float minChip = chipFontForMinScreenPixels(minScreenPx, DrawGL.textRendererSurfaceScale(), view);
        if (fontSize >= minChip) {
            return fontSize;
        }
        float viewW;
        if (glCanvas != null && glCanvas.getWidth() > 0 && view >= 1e-3f) {
            viewW = glCanvas.getWidth() / view;
        } else if (clip != null && clip.getWidth() > 1e-3f) {
            viewW = clip.getWidth();
        } else {
            viewW = chip != null ? chip.getSizeX() : 0f;
        }
        return DrawGL.fontSizeToFitWidth(minChip, lines, viewW * 0.92f);
    }

    /** Amber reminder while file playback direction is backwards. */
    private static final Color BACKWARDS_PLAYBACK_OVERLAY_COLOR = new Color(1f, 0.78f, 0.15f, 0.95f);

    /**
     * Stays on while the file playhead is moving backward (negative timeslice),
     * near the top of the view. Drops toward the bottom while the recording
     * overlay is using the top. Uses {@link AbstractAEPlayer#isPlayingForwards()}
     * because that sign is what {@code readPacketByTime} and the clock follow.
     * {@link AbstractAEPlayer.PlaybackDirection} can disagree after a reverse
     * slice is re-read forward.
     */
    private void drawBackwardsPlaybackOverlayIfNeeded(final GLAutoDrawable drawable) {
        AEViewer viewer = resolveAeViewer();
        if (viewer == null || viewer.getPlayMode() != AEViewer.PlayMode.PLAYBACK) {
            return;
        }
        AbstractAEPlayer player = viewer.getAePlayer();
        if (player == null || player.isPlayingForwards()) {
            return;
        }
        String line = "Backwards";
        boolean recording = viewer.isShowRecordingOverlay() && viewer.isRecordingEnabled();
        float yFrac = recording ? 0.12f : 0.90f;
        try {
            GL2 gl = drawable.getGL().getGL2();
            float maxW = Math.max(8f, chip.getSizeX() * 0.85f);
            float fontsize = overlayFontSize(10f);
            fontsize = DrawGL.fontSizeToFitWidth(fontsize, new String[]{line}, maxW);
            float xpos = getViewportCenterX();
            float y = getViewportYAtFraction(yFrac);
            beginHudChipScale(gl, xpos, y);
            DrawGL.drawStringDropShadow(fontsize, xpos, y, .5f, BACKWARDS_PLAYBACK_OVERLAY_COLOR, line);
            endHudChipScale(gl);
        } catch (GLException e) {
            log.log(Level.FINE, "backwards playback overlay: {0}", e.toString());
        }
    }

    /**
     * Blinks a red {@code Timestamps frozen} caption while
     * {@link AEViewer#isEventTimestampsFrozen()} is set. On for
     * {@link #FROZEN_TIMESTAMP_OVERLAY_ON_MS} of each
     * {@link #FROZEN_TIMESTAMP_OVERLAY_PERIOD_MS}.
     */
    private void drawFrozenTimestampOverlayIfNeeded(final GLAutoDrawable drawable) {
        AEViewer viewer = resolveAeViewer();
        if (viewer == null || !viewer.isEventTimestampsFrozen()) {
            return;
        }
        if (System.currentTimeMillis() % FROZEN_TIMESTAMP_OVERLAY_PERIOD_MS >= FROZEN_TIMESTAMP_OVERLAY_ON_MS) {
            return;
        }
        String line = "Timestamps frozen";
        try {
            GL2 gl = drawable.getGL().getGL2();
            float maxW = Math.max(8f, chip.getSizeX() * 0.85f);
            float fontsize = overlayFontSize(10f);
            fontsize = DrawGL.fontSizeToFitWidth(fontsize, new String[]{line}, maxW);
            float xpos = getViewportCenterX();
            float y = getViewportYAtFraction(0.55f);
            beginHudChipScale(gl, xpos, y);
            DrawGL.drawStringDropShadow(fontsize, xpos, y, .5f, FROZEN_TIMESTAMP_OVERLAY_COLOR, line);
            endHudChipScale(gl);
        } catch (GLException e) {
            log.log(Level.FINE, "frozen timestamp overlay: {0}", e.toString());
        }
    }

    /**
     * Pale-blue time near the bottom of the chip view while the playback slider
     * is dragged, or always during file playback if
     * {@link AEViewer#isSliderTimeOverlayAlways()} (relative or absolute; see
     * {@link AEViewer#isSliderTimeOverlayAbsolute()}). Analog clock (or
     * stopwatch) at the lower-left of the viewport when
     * {@link AEViewer#isShowAnalogClock()}, with {@code hh:mm:ss.dd} above the
     * face and the date below; otherwise the digital caption.
     */
    private void drawSliderSeekTimeOverlayIfNeeded(final GLAutoDrawable drawable) {
        AEViewer viewer = resolveAeViewer();
        if (viewer == null) {
            return;
        }
        AEViewer.SliderSeekOverlay overlay = viewer.getSliderSeekOverlay();
        if (overlay == null || overlay.text == null || overlay.text.isEmpty()) {
            return;
        }
        String text = overlay.text;
        try {
            GL2 gl = drawable.getGL().getGL2();
            boolean analog = viewer.isShowAnalogClock();
            float s = getHudChipScale();
            if (analog) {
                float analogRadius = overlayFontSize(33);
                float margin = overlayFontSize(2) * s;
                boolean analogDate = overlay.absolute && overlay.dateText != null;
                float analogCx = getViewportXAtFraction(0f) + margin + analogRadius * s;
                float captionFont = overlayFontSize(8 / 1.3f);
                float dateLine = analogDate ? DrawGL.lineHeight(captionFont) : 0f;
                float analogCy = getViewportYAtFraction(0f) + margin
                        + (analogRadius + (analogDate ? dateLine * 1.15f : 0f)) * s;
                beginHudChipScale(gl, analogCx, analogCy);
                Color accent = SLIDER_SEEK_OVERLAY_COLOR;
                Color face = new Color(0.08f, 0.10f, 0.14f, 0.62f);
                if (overlay.absolute) {
                    int h = overlay.hourOfDay;
                    if (h >= 18 || h < 6) {
                        accent = new Color(0.50f, 0.68f, 1f);
                    } else {
                        accent = new Color(1f, 0.92f, 0.50f);
                    }
                    DrawGL.drawAnalogClock(gl, analogCx, analogCy, analogRadius,
                            overlay.hour12, overlay.minute, overlay.second, overlay.milli, accent, face);
                    if (analogDate) {
                        float dateX = analogCx - analogRadius;
                        float dateY = analogCy - analogRadius - DrawGL.lineHeight(captionFont) * 1.05f;
                        DrawGL.drawStringDropShadow(captionFont, dateX, dateY, 0f,
                                SLIDER_SEEK_OVERLAY_COLOR, overlay.dateText);
                    }
                } else {
                    DrawGL.drawAnalogStopwatch(gl, analogCx, analogCy, analogRadius,
                            overlay.hourOfDay, overlay.minute, overlay.second, overlay.milli, accent, face);
                }
                if (overlay.timeText != null && !overlay.timeText.isEmpty()) {
                    float timeY = analogCy + analogRadius + DrawGL.lineHeight(captionFont) * 0.25f;
                    DrawGL.drawStringDropShadow(captionFont, analogCx, timeY, 0.5f,
                            SLIDER_SEEK_OVERLAY_COLOR, overlay.timeText);
                }
                endHudChipScale(gl);
                return;
            }
            float maxW = chip.getSizeX() * 0.92f;
            float fontsize = sliderSeekDigitalFontSize();
            fontsize = DrawGL.fontSizeToFitWidth(fontsize, new String[]{text}, maxW);
            float xpos = getViewportCenterX();
            float y = getViewportYAtFraction(0.07f);
            beginHudChipScale(gl, xpos, y);
            DrawGL.drawStringDropShadow(fontsize, xpos, y, .5f, SLIDER_SEEK_OVERLAY_COLOR, text);
            endHudChipScale(gl);
        } catch (GLException e) {
            log.log(Level.FINE, "slider seek overlay: {0}", e.toString());
        }
    }

    /**
     * Chip-pixel size for the digital playback-time caption. {@link #overlayFontSize}
     * grows with chip width so a DAVIS346 caption stays a similar fraction of the
     * view; on a wide window (FlyBox is 2240 px across) that fraction is a banner.
     * Keep the unzoomed on-screen size near 18 pt, and never larger than the
     * 346-wide size.
     */
    private float sliderSeekDigitalFontSize() {
        final float at346 = overlayFontSize(16f);
        // 18 pt at 96 dpi. Clip scale is canvas pixels per chip pixel.
        final float targetScreenPx = 18f * (96f / 72f);
        float scale = getClipArea().getUnzoomedScale();
        if (scale < 1e-3f) {
            return Math.min(at346, 18f);
        }
        return Math.max(DrawGL.MIN_FONT_SIZE, Math.min(at346, targetScreenPx / scale));
    }

    private static final Color SKIP_RENDER_OVERLAY_COLOR = new Color(1f, 0.85f, 0.2f, 0.85f);

    private AEViewer resolveAeViewer() {
        if (chip instanceof AEChip) {
            AEViewer v = ((AEChip) chip).getAeViewer();
            if (v != null) {
                return v;
            }
        }
        return aeViewer;
    }

    /**
     * True when a filter requested skip of chip pixmap rendering, or when the
     * Welcome / opening overlay is active (WAITING, no open hardware). In both
     * cases DisplayMethod (APS, DVS, IMU, frame markers) and annotations are
     * omitted so the overlay is not painted over leftover events.
     */
    private boolean shouldSkipChipDisplay() {
        if (isWelcomeOverlayActive()) {
            return true;
        }
        AEViewer v = resolveAeViewer();
        return v != null && v.isSkipChipRenderingRequested() && !v.isJaerAviRecordingActive();
    }

    /**
     * Same gates as {@link #drawWelcomeOverlayIfNeeded}: WAITING, no open
     * camera, overlay not cleared. Multiple Interface devices and in-progress
     * USB open both use this so the chip pixmap is blank.
     */
    private boolean isWelcomeOverlayActive() {
        String[] lines = welcomeOverlayLines;
        if (lines != null && lines.length == 0) {
            return false;
        }
        if (!(chip instanceof AEChip)) {
            return false;
        }
        AEChip aeChip = (AEChip) chip;
        AEViewer viewer = aeChip.getAeViewer();
        if (viewer == null) {
            viewer = aeViewer;
        }
        if (viewer == null || viewer.getPlayMode() != AEViewer.PlayMode.WAITING || viewer.isSuppressHardwareOpen()) {
            return false;
        }
        if (chip.getCanvas() != null && chip.getCanvas() != this) {
            return false;
        }
        HardwareInterface hw = aeChip.getHardwareInterface();
        if (hw != null && hw.isOpen() && (viewer == null || !viewer.isCameraOpenInProgress())) {
            return false;
        }
        return true;
    }

    /**
     * Overlay when a filter called
     * {@link AEViewer#setSkipChipRenderingOverlay(String)}. Centered on the
     * blank canvas so it names what is blocking the rendering update.
     */
    private void drawSkipChipRenderingOverlayIfNeeded(final GLAutoDrawable drawable) {
        AEViewer viewer = resolveAeViewer();
        if (viewer == null || viewer.isJaerAviRecordingActive()) {
            return;
        }
        String text = viewer.getSkipChipRenderingOverlay();
        if (text == null || text.isEmpty()) {
            return;
        }
        String[] lines = text.split("\n", -1);
        try {
            GL2 gl = drawable.getGL().getGL2();
            if (renderer == null) {
                renderer = new TextRenderer(new Font("SansSerif", Font.PLAIN, 36), true, true);
                renderer.setUseVertexArrays(false);
            }
            float maxW = chip.getSizeX() * 0.92f;
            float maxH = Math.max(8f, chip.getSizeY() * 0.10f);
            float scale = Float.MAX_VALUE;
            Rectangle2D[] bounds = new Rectangle2D[lines.length];
            for (int i = 0; i < lines.length; i++) {
                bounds[i] = renderer.getBounds(lines[i]);
                if (bounds[i].getWidth() > 0) {
                    scale = Math.min(scale, (float) (maxW / bounds[i].getWidth()));
                }
                if (bounds[i].getHeight() > 0) {
                    scale = Math.min(scale, (float) (maxH / bounds[i].getHeight()));
                }
            }
            if (scale == Float.MAX_VALUE || scale <= 0) {
                scale = 0.25f;
            }
            float lineSpace = 0;
            if (lines.length > 0 && bounds[0].getHeight() > 0) {
                lineSpace = (float) bounds[0].getHeight() * scale * 1.35f;
            }
            float blockH = lines.length == 0 ? 0
                    : ((lines.length - 1) * lineSpace) + (float) bounds[0].getHeight() * scale;
            float y = getViewportCenterY() - blockH / 2f;
            beginHudChipScale(gl);
            renderer.begin3DRendering();
            renderer.setColor(SKIP_RENDER_OVERLAY_COLOR);
            for (int i = 0; i < lines.length; i++) {
                float x = getViewportCenterX() - (float) (bounds[i].getWidth() * scale / 2f);
                renderer.draw3D(lines[i], x, y + (lines.length - 1 - i) * lineSpace, 0, scale);
            }
            renderer.end3DRendering();
            endHudChipScale(gl);
        } catch (GLException e) {
            log.log(Level.FINE, "skip-render overlay: {0}", e.toString());
        }
    }

    /**
     * Overlay while File → Remote sinks are publishing (ROS2 / Foxglove, DNN mmap, OpenCV MJPEG).
     * Stacked from the bottom of the chip view. Gated by
     * {@link AEViewer#isShowRosOutputOverlay()},
     * {@link AEViewer#isShowDnnSharedMemoryOverlay()}, and
     * {@link AEViewer#isShowOpenCvOutputOverlay()}.
     */
    private void drawRemoteOutputOverlaysIfNeeded(final GLAutoDrawable drawable) {
        if (!(chip instanceof AEChip)) {
            return;
        }
        AEChip aeChip = (AEChip) chip;
        AEViewer viewer = aeChip.getAeViewer();
        if (viewer == null) {
            viewer = aeViewer;
        }
        if (viewer == null) {
            return;
        }
        float y = getViewportYAtFraction(0.08f);
        if (viewer.isShowRosOutputOverlay()) {
            net.sf.jaer.eventio.ros2.ROSOutput ros = net.sf.jaer.eventio.ros2.ROSOutput.find(aeChip);
            if (ros != null && ros.isFilterEnabled()) {
                y = drawCenteredStatusOverlay(drawable, y, ros.getOverlayText());
            }
        }
        if (viewer.isShowDnnSharedMemoryOverlay()) {
            net.sf.jaer.util.avioutput.DNNOutputViaSharedMemory dnn
                    = net.sf.jaer.util.avioutput.DNNOutputViaSharedMemory.find(aeChip);
            if (dnn != null && dnn.isFilterEnabled()) {
                y = drawCenteredStatusOverlay(drawable, y, dnn.getOverlayText());
            }
        }
        if (viewer.isShowOpenCvOutputOverlay()) {
            net.sf.jaer.eventio.opencv.OpenCVOutput opencv
                    = net.sf.jaer.eventio.opencv.OpenCVOutput.find(aeChip);
            if (opencv != null && opencv.isFilterEnabled()) {
                y = drawCenteredStatusOverlay(drawable, y, opencv.getOverlayText());
            }
        }
    }

    /**
     * Centered multi-line status text, white with drop shadow, font shrunk so
     * the longest line fits the chip width. First line is {@code Streaming Active:}.
     * Returns the chip-Y just above the block so another overlay can stack on top.
     */
    private float drawCenteredStatusOverlay(final GLAutoDrawable drawable, float yChip, String text) {
        if (text == null || text.isEmpty()) {
            return yChip;
        }
        String[] lines = ("Streaming Active:\n" + text).split("\n", -1);
        try {
            GL2 gl = drawable.getGL().getGL2();
            float chipW = Math.max(1, chip.getSizeX());
            float fontsize = overlayFontSize(12);
            fontsize = DrawGL.fontSizeToFitWidth(fontsize, lines, chipW * 0.94f);
            float lineSpace = fontsize * 2.2f;
            float xpos = getViewportCenterX();
            beginHudChipScale(gl, xpos, yChip);
            for (int i = 0; i < lines.length; i++) {
                float y = yChip + (lines.length - 1 - i) * lineSpace;
                DrawGL.drawStringDropShadow(fontsize, xpos, y, .5f, Color.white, lines[i]);
            }
            endHudChipScale(gl);
            return yChip + lines.length * lineSpace + chip.getSizeY() * 0.02f;
        } catch (GLException e) {
            log.log(Level.FINE, "status overlay: {0}", e.toString());
            return yChip;
        }
    }

    /**
     * Sets centered welcome overlay lines. {@code null} restores
     * {@link Welcome#linesFor(AEViewer)} defaults. An empty array suppresses
     * drawing (see {@link #clearWelcomeOverlay()}).
     * Visibility is still gated by WAITING / no-open-hardware in
     * {@link #drawWelcomeOverlayIfNeeded}.
     *
     * @param lines overlay lines, {@code null} for defaults, empty to hide
     */
    public void setWelcomeOverlay(String[] lines) {
        welcomeOverlayLines = lines;
    }

    /**
     * Stops drawing the welcome overlay even while WAITING.
     */
    public void clearWelcomeOverlay() {
        welcomeOverlayLines = new String[0];
    }

    /**
     * Lines that will be drawn (defaults from {@link Welcome} if none were set).
     *
     * @return overlay lines, never {@code null}; empty if cleared
     */
    public String[] getWelcomeOverlay() {
        String[] lines = welcomeOverlayLines;
        if (lines != null) {
            return lines;
        }
        return Welcome.linesFor(resolveAeViewer());
    }

    /**
     * Centered welcome text when waiting with no open hardware (blank AEChip view).
     * Copy comes from {@link #setWelcomeOverlay(String[])} or {@link Welcome}.
     */
    private void drawWelcomeOverlayIfNeeded(final GLAutoDrawable drawable) {
        if (!isWelcomeOverlayActive()) {
            return;
        }
        String[] lines = welcomeOverlayLines;
        AEViewer viewer = resolveAeViewer();
        if (lines == null) {
            lines = Welcome.linesFor(viewer);
        }
        if (lines == null || lines.length == 0) {
            return;
        }
        try {
            GL2 gl = drawable.getGL().getGL2();
            // ~1.5× smaller than initial welcome overlay sizing
            float fontsize = overlayFontSize(10 / 1.5f);
            float scale = 1f;
            if (fontsize < 10) {
                fontsize *= 2;
                scale = .5f;
            }
            beginHudChipScale(gl);
            gl.glPushMatrix();
            gl.glScalef(scale, scale, scale);
            float lineSpace = fontsize * 1.55f;
            float blockH = lineSpace * lines.length;
            float xpos = getViewportCenterX() / scale;
            float y = getViewportCenterY() / scale + (blockH / 2f) - fontsize;
            for (String line : lines) {
                DrawGL.drawStringDropShadow(fontsize, xpos, y, .5f, Color.white, line);
                y -= lineSpace;
            }
            gl.glPopMatrix();
            endHudChipScale(gl);
        } catch (GLException e) {
            log.log(Level.FINE, "welcome overlay: {0}", e.toString());
        }
    }

    /**
     * Show USB speed/topology on the chip view for {@link #USB_LINK_OVERLAY_MS}
     * after a live camera open (AEChip already matched). Pass {@code null} to
     * hide immediately (unplug / WAITING).
     */
    public void showUsbLinkOverlay(String text) {
        if (text == null || text.isEmpty()) {
            clearUsbLinkOverlay();
            return;
        }
        usbLinkOverlayText = text;
        usbLinkOverlayUntilMs = System.currentTimeMillis() + USB_LINK_OVERLAY_MS;
    }

    /** Hide the USB bus-speed overlay (unplug, Interface → None, Welcome). */
    public void clearUsbLinkOverlay() {
        usbLinkOverlayText = null;
        usbLinkOverlayUntilMs = 0;
    }

    private void drawUsbLinkOverlayIfNeeded(final GLAutoDrawable drawable) {
        String text = usbLinkOverlayText;
        if (text == null || text.isEmpty()) {
            return;
        }
        if (isWelcomeOverlayActive()) {
            // Unplug returns WAITING while the 3 s overlay is still armed; do not
            // paint SuperSpeed text over Welcome / Opening.
            return;
        }
        if (System.currentTimeMillis() > usbLinkOverlayUntilMs) {
            usbLinkOverlayText = null;
            return;
        }
        try {
            GL2 gl = drawable.getGL().getGL2();
            String[] lines = text.split("\n", -1);
            float chipW = Math.max(1, chip.getSizeX());
            float fontsize = overlayFontSize(6);
            fontsize = DrawGL.fontSizeToFitWidth(fontsize, lines, chipW * 0.94f);
            float lineSpace = fontsize * 2.0f;
            float blockH = lineSpace * lines.length;
            float xpos = getViewportCenterX();
            float y = getViewportCenterY() + (blockH / 2f) - fontsize;
            beginHudChipScale(gl);
            for (String line : lines) {
                DrawGL.drawStringDropShadow(fontsize, xpos, y, .5f, Color.white, line);
                y -= lineSpace;
            }
            endHudChipScale(gl);
        } catch (GLException e) {
            log.log(Level.FINE, "USB link overlay: {0}", e.toString());
        }
    }

    public void displayChanged(final GLAutoDrawable drawable, final boolean modeChanged, final boolean deviceChanged) {
        log.info("display changed");
//		 should be empty according to jogl user guide.
    }

    /**
     * angle in degrees around x axis of 3d display, negative when rotated
     * upwards
     */
    public float getAnglex() {
        return anglex;
    }

    /**
     * angle in degrees around y axis of 3d display, negative when rotated
     * leftwards
     */
    public float getAngley() {
        return angley;
    }

    /**
     * The actual drawing surface is a Canvas and this method returns a
     * reference to it.
     *
     * @return the actual drawing Canvas.
     */
    public Canvas getCanvas() {
        return glCanvas;
    }

    /**
     * Pixel drawing scale. 1 chip pixel is rendered to getScale() screen
     * pixels. To obtain chip pixel units from screen pixels, divide screen
     * pixels by <code>getScale()</code>. Conversely, to scale chip pixels to
     * screen pixels, multiply by <code>getScale()</code>.
     *
     * @return scale in screen pixels/chip pixel.
     */
    public float getScale() {
        return getZoom().getClipArea().getScale();
    }

    /**
     * glPixelZoom factors for {@link GL2#glDrawPixels}: viewport uses surface
     * (device) pixels while clip bounds use component (logical) pixels.
     */
    public float getPixelZoomX(GLAutoDrawable drawable) {
        final int componentW = Math.max(1, getCanvas().getWidth());
        return getScale() * drawable.getSurfaceWidth() / componentW;
    }

    public float getPixelZoomY(GLAutoDrawable drawable) {
        final int componentH = Math.max(1, getCanvas().getHeight());
        return getScale() * drawable.getSurfaceHeight() / componentH;
    }

    /**
     * A utility method that returns an AWT Color from float rgb values
     */
    protected final Color getPixelColor(final float red, final float green, final float blue) {
        final int r = (int) (colorScale * red);
        final int g = (int) (colorScale * green);
        final int b = (int) (colorScale * blue);
        final int value = ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | ((b & 0xFF) << 0);
        return new Color(value);
    }

    private boolean mouseWasInsideChipBounds = true;

    /**
     * Finds the current AEChip pixel mouse position, or center of array if not
     * inside.
     *
     * @return the AEChip pixel, clipped to the bounds of the AEChip
     */
    public Point getMousePixel() {
        final Point mp = getCanvas().getMousePosition();
        if (mp == null) {
            return null;
        }
        return getPixelFromMousePoint(mp);
    }

    /**
     * Returns state of mouse from last call to getChipPixelFromMousePoint; true
     * if mouse inside bounds of chip drawing area.
     *
     * @return true if was inside, false otherwise.
     */
    public boolean wasMousePixelInsideChipBounds() {
        return mouseWasInsideChipBounds;
    }

    /**
     * Takes a MouseEvent and returns the AEChip pixel.
     *
     * @return pixel x,y location (integer point) from MouseEvent. Accounts for
     * scaling and borders of chip display area. Always returns nearest pixel.
     */
    public Point getPixelFromMouseEvent(final MouseEvent evt) {
        final Point mp = evt.getPoint();
        if (mp == null || glCanvas == null) {
            return null;
        }
        Point p = getPixelFromMousePoint(mp);
        if (p == null) {
            return null;
        }
        clipPoint(p);
        return p;
    }

    /**
     * Takes a MouseEvent and returns the AEChip pixel.
     *
     * @return pixel x,y location (integer point) from MouseEvent. Accounts for
     * scaling and borders of chip display area. Can be outside chip boundaries.
     */
    private Point getPixelFromMouseEventUnclipped(final MouseEvent evt) {
        final Point mp = evt.getPoint();
        if (mp == null || glCanvas == null) {
            return null;
        }
        return getPixelFromMousePoint(mp);
    }

    /**
     * Finds the chip pixel from a ChipCanvas point. From
     * <a href="http://processing.org/discourse/yabb_beta/YaBB.cgi?board=OpenGL;action=display;num=1176483247">this
     * forum link</a>.
     *
     * @param mp a Point in ChipCanvas (i.e. screen) pixels.
     * @return the AEChip pixel (not clipped to chip boundaries) or null if not
     * valid.
     */
    private Point getPixelFromMousePoint(final Point mp) {
        if (mp == null || glCanvas == null) {
            return null;
        }
        getZoom().computeMouseFrac(mp);

        int x = (int) ((mp.getX() / getScale()) + getClipArea().getLeft());
        int y = (int) (((glCanvas.getHeight() - mp.getY()) / getScale()) + getClipArea().getBottom());
//
        final Point p = new Point(x, y);
        mouseWasInsideChipBounds = !((p.x < 0) || (p.x > (chip.getSizeX() - 1)) || ((p.y < 0) | (p.y > (chip.getSizeY() - 1))));
        log.fine(String.format("chip pixel=%s mouseFrac=%s", p, getZoom().mouseFrac));
        return p;

//        final double wcoord[] = new double[3];// wx, wy, wz;// returned xyz coords
//        // this method depends on current GL context being the one that is used for rendering.
//        // the display method should not push/pop the matrix stacks!!
////        synchronized (glCanvas.getTreeLock()) {
//        try {
//            if (hasAppleRetinaDisplay()) {
//                mp.x *= 2;
//                mp.y *= 2;
//            }
//            final int ret = glCanvas.getContext().makeCurrent();
//            if (ret != GLContext.CONTEXT_CURRENT) {
//                throw new GLException("couldn't make context current");
//            }
//
//            final int viewport[] = new int[4];
//            final double mvmatrix[] = new double[16];
//            final double projmatrix[] = new double[16];
//            int realy = 0;// GL y coord pos
//            // set up a floatbuffer to get the depth buffer value of the mouse position
//            final GL2 gl = glCanvas.getContext().getGL().getGL2();
//            checkGLError(gl, glu, "before getting mouse point");
//            gl.glGetIntegerv(GL.GL_VIEWPORT, viewport, 0);
//            gl.glGetDoublev(GLMatrixFunc.GL_MODELVIEW_MATRIX, mvmatrix, 0);
//            gl.glGetDoublev(GLMatrixFunc.GL_PROJECTION_MATRIX, projmatrix, 0);
//            /* note viewport[3] is height of window in pixels */
//            realy = viewport[3] - (int) mp.getY() - 1;
//            // Get the depth buffer value at the mouse position. have to do height-mouseY, as GL puts 0,0 in the bottom
//            // left, not top left.
//            checkGLError(gl, glu, "after getting modelview and projection matrices in getMousePoint");
//            final FloatBuffer fb = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asFloatBuffer();
//            gl.glReadPixels(mp.x, realy, 1, 1, GL2.GL_DEPTH_COMPONENT, GL.GL_FLOAT, fb);
////                checkGLError(gl, glu, "after readPixels in getMousePoint");
//            final float z = fb.get(0); // assume we want z=0 value of mouse point
//            glu.gluUnProject(mp.getX(), realy, z, mvmatrix, 0, projmatrix, 0, viewport, 0, wcoord, 0);
//            checkGLError(gl, glu, "after gluUnProject in getting mouse point");
//            final Point p = new Point();
//            p.x = (int) Math.round(wcoord[0]);
//            p.y = (int) Math.round(wcoord[1]);
//            if ((p.x < 0) || (p.x > (chip.getSizeX() - 1)) || ((p.y < 0) | (p.y > (chip.getSizeY() - 1)))) {
//                mouseWasInsideChipBounds = false;
//            } else {
//                mouseWasInsideChipBounds = true;
//            }
//            log.info("Mouse xy=" + mp.getX() + "," + mp.getY() + "  realy=" + realy + "   Pixel x,y=" + p.x + "," + p.y + " mouseWasInsideChipBounds=" + mouseWasInsideChipBounds);
////            clipPoint(p);
//
//            return p;
//        } catch (final GLException e) {
//            log.warning("couldn't make GL context current, mouse position meaningless: " + e.toString());
//        } finally {
//            if (glCanvas.getContext().isCurrent()) {
//                glCanvas.getContext().release();
//            }
//        }
//        return null;
//   
    }

    protected final int getPixelRGB(final float red, final float green, final float blue) {
        final int r = (int) (colorScale * red);
        final int g = (int) (colorScale * green);
        final int b = (int) (colorScale * blue);
        final int value = ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | ((b & 0xFF) << 0);
        return value;
    }

    @Override
    public void init(final GLAutoDrawable drawable) {
        // glCanvas.setGL(new DebugGL(glCanvas.getGL()));
        GL2 gl = null;
        try {
            gl = drawable.getGL().getGL2();
        } catch (com.jogamp.opengl.GLException e) {
            log.log(Level.SEVERE, "Cannot make a frame that is GL2 capable; you might need to update your graphics driver", e);
            return;
        }

        log.info("OpenGL implementation is: " + gl.getClass().getName() + "\nGL_VENDOR: "
                + gl.glGetString(GL.GL_VENDOR) + "\nGL_RENDERER: " + gl.glGetString(GL.GL_RENDERER) + "\nGL_VERSION: "
                + gl.glGetString(GL.GL_VERSION) // + "\nGL_EXTENSIONS: " + gl.glGetString(GL.GL_EXTENSIONS)
        );
        final float glVersion = Float.parseFloat(gl.glGetString(GL.GL_VERSION).substring(0, 3));
        if (glVersion < 1.3f) {
            log.warning("\n\n*******************\nOpenGL version "
                    + glVersion
                    + " < 1.3, some features may not work and program may crash\nTry switching from 16 to 32 bit color if you have decent graphics card\n\n");
        }
        // System.out.println("GLU_EXTENSIONS: "+glu.gluGetString(GLU.GLU_EXTENSIONS));

//        gl.setSwapInterval(0);
        gl.glShadeModel(GLLightingFunc.GL_FLAT);
        resetFixedFunctionState(gl);
        if (chip != null && chip.getNumPixels() > 0) {
            ZCLIP = chip.getMaxSize();
            unzoom();
        }

        gl.glClearColor(0, 0, 0, 0f);
        gl.glClear(GL.GL_COLOR_BUFFER_BIT);
        gl.glLoadIdentity();

        gl.glRasterPos3f(0, 0, 0);
        gl.glColor3f(1, 1, 1);
        glut.glutBitmapString(GLUT.BITMAP_HELVETICA_18, "Initialized display");
        checkGLError(gl, glu, "after init");
    }

    /**
     * Clears shader / texture-unit state left by a previous AEChip on a reused
     * {@link GLCanvas} (CDAVIS GPU display leaves {@code GL_TEXTURE1} and a
     * program bound). Event-only chips then draw with the fixed-function path.
     */
    public static void resetFixedFunctionState(final GL2 gl) {
        if (gl == null) {
            return;
        }
        gl.glUseProgram(0);
        gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
        gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, 0);
        gl.glActiveTexture(GL.GL_TEXTURE0);
        gl.glBindTexture(GL.GL_TEXTURE_2D, 0);
        gl.glDisable(GL.GL_TEXTURE_2D);
        gl.glDisable(GL.GL_BLEND);
        gl.glDisable(GL2.GL_ALPHA_TEST);
        gl.glDisable(GL.GL_DEPTH_TEST);
        gl.glDisable(GL.GL_SCISSOR_TEST);
        gl.glDisable(GL.GL_CULL_FACE);
        gl.glDisable(GL2.GL_LIGHTING);
        gl.glDisable(GL.GL_STENCIL_TEST);
        // TextRenderer / gluDisk can leave these set. They are not in the enables
        // above, and a stuck color mask or scissor blanks the chip until restart
        // even after the filter that caused it is disabled.
        gl.glColorMask(true, true, true, true);
        gl.glDepthMask(true);
        gl.glDisableClientState(GL2.GL_VERTEX_ARRAY);
        gl.glDisableClientState(GL2.GL_COLOR_ARRAY);
        gl.glDisableClientState(GL2.GL_TEXTURE_COORD_ARRAY);
        gl.glDisableClientState(GL2.GL_NORMAL_ARRAY);
        gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
        gl.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 1);
        gl.glPixelStorei(GL2.GL_UNPACK_ROW_LENGTH, 0);
        gl.glPixelStorei(GL2.GL_UNPACK_SKIP_PIXELS, 0);
        gl.glPixelStorei(GL2.GL_UNPACK_SKIP_ROWS, 0);
    }

    private ZoomMouseAdaptor zoomMouseAdaptor;

    protected void initComponents() {
        if (getRenderer() != null && glCanvas != null) {
            zoomMouseAdaptor = new ZoomMouseAdaptor();
            glCanvas.addMouseListener(zoomMouseAdaptor);
            glCanvas.addMouseMotionListener(zoomMouseAdaptor);
        }
    }

    public boolean is3DEnabled() {
        return displayMethod instanceof DisplayMethod3D;
    }

    /**
     * True while the user is actively dragging a 3D rotate/pan. Becomes false
     * after {@link #INTERACTION_PREVIEW_PAUSE_MS} of no motion (button may
     * still be down) so display methods can draw events and labels again.
     */
    public boolean isInteractionPreview3d() {
        return interactionPreview3d;
    }

    private void setInteractionPreview3d(boolean preview) {
        interactionPreview3d = preview;
    }

    /** Start or continue 3D interaction preview; arm pause-to-full-render timer. */
    private void begin3dInteractionPreview() {
        setInteractionPreview3d(true);
        armInteractionPreviewPauseTimer();
    }

    /** Full 3D render; stop the pause timer (mouse released). */
    private void end3dInteractionPreview() {
        setInteractionPreview3d(false);
        if (interactionPreview3dPauseTimer != null) {
            interactionPreview3dPauseTimer.stop();
        }
    }

    private void armInteractionPreviewPauseTimer() {
        Runnable arm = () -> {
            if (interactionPreview3dPauseTimer == null) {
                interactionPreview3dPauseTimer = new javax.swing.Timer(INTERACTION_PREVIEW_PAUSE_MS, e -> {
                    setInteractionPreview3d(false);
                    repaint();
                });
                interactionPreview3dPauseTimer.setRepeats(false);
            }
            interactionPreview3dPauseTimer.setInitialDelay(INTERACTION_PREVIEW_PAUSE_MS);
            interactionPreview3dPauseTimer.restart();
        };
        if (javax.swing.SwingUtilities.isEventDispatchThread()) {
            arm.run();
        } else {
            javax.swing.SwingUtilities.invokeLater(arm);
        }
    }

    /**
     * Used for active rendering. You call this when you want to actively render
     * the frame. Internally, this calls the display() method of the drawable,
     * which by callback to display(GLAutoDrawable). If openGL is disabled, then
     * it calls paint() directly.
     *
     * @see #display(com.jogamp.opengl.GLAutoDrawable)
     */
    public void paintFrame() {
        if (glCanvas == null || skipGlBecauseWindowGeometry()) {
            return;
        }
//        synchronized (glCanvas.getTreeLock()) {
        try {
//                glCanvas.getContext().makeCurrent();
            glCanvas.display(); // we call the glCanvas's display method that ends up calling us back via our local
            // display(GLAutoDrawable)!! very important to get this right
        } catch (final GLException e) {
            if (!(e.getCause() instanceof InterruptedException)) {
                log.warning(e.toString());
            }
        } catch (final RuntimeException ie) {
            if (!(ie.getCause() instanceof InterruptedException)) {
                log.warning(ie.toString());
                ie.printStackTrace();
            }
        } finally {
//                glCanvas.getContext().release();
        }
//        }
    }

    /**
     * True while the AEViewer window is being moved or resized, including
     * dragged onto another screen. Skip JOGL so NVIDIA/X11 does not SIGSEGV in
     * {@code glDrawArrays} from {@code TextRenderer}.
     */
    public boolean shouldSuppressGlForWindowGeometry() {
        return System.currentTimeMillis() < suppressGlUntilMs;
    }

    /**
     * Called from {@link AEViewer} on move/resize. Also used when
     * {@link #display} sees a {@link GraphicsDevice} change.
     */
    public void onWindowGeometryChanging() {
        suppressGlUntilMs = System.currentTimeMillis() + WINDOW_GEOMETRY_SETTLE_MS;
        // Do not setIgnoreRepaint(true): after a Windows resize the WGL surface
        // needs AWT paint/reshape, and ViewLoop then never fills the canvas.
        Runnable armTimer = () -> {
            if (windowGeometrySettleTimer == null) {
                windowGeometrySettleTimer = new javax.swing.Timer(WINDOW_GEOMETRY_SETTLE_MS, e -> onWindowGeometrySettled());
                windowGeometrySettleTimer.setRepeats(false);
            }
            windowGeometrySettleTimer.setInitialDelay(WINDOW_GEOMETRY_SETTLE_MS);
            windowGeometrySettleTimer.restart();
        };
        if (javax.swing.SwingUtilities.isEventDispatchThread()) {
            armTimer.run();
        } else {
            javax.swing.SwingUtilities.invokeLater(armTimer);
        }
    }

    private boolean skipGlBecauseWindowGeometry() {
        if (shouldSuppressGlForWindowGeometry()) {
            return true;
        }
        GraphicsDevice now = currentWindowGraphicsDevice();
        if (now != null && !sameGraphicsDevice(lastGraphicsDevice, now)) {
            if (lastGraphicsDevice != null) {
                log.info("OpenGL display on a different screen than last frame ("
                        + lastGraphicsDevice.getIDstring() + " -> " + now.getIDstring()
                        + "); skipping until the window settles");
                dropTextRenderersWithoutDispose();
                onWindowGeometryChanging();
                lastGraphicsDevice = now;
                return true;
            }
            lastGraphicsDevice = now;
        }
        return false;
    }

    private static boolean sameGraphicsDevice(GraphicsDevice a, GraphicsDevice b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        String ida = a.getIDstring();
        String idb = b.getIDstring();
        return ida != null && ida.equals(idb);
    }

    private void onWindowGeometrySettled() {
        GraphicsDevice now = currentWindowGraphicsDevice();
        if (now != null && lastGraphicsDevice != null && !sameGraphicsDevice(lastGraphicsDevice, now)) {
            log.info("AEViewer moved to a different screen (" + lastGraphicsDevice.getIDstring()
                    + " -> " + now.getIDstring()
                    + "); dropping GL text renderers without dispose()");
            dropTextRenderersWithoutDispose();
        }
        if (now != null) {
            lastGraphicsDevice = now;
        }
        suppressGlUntilMs = 0L;
        getClipArea().setDirty();
        if (glCanvas != null) {
            glCanvas.repaint();
        }
    }

    private GraphicsDevice currentWindowGraphicsDevice() {
        if (glCanvas == null) {
            return null;
        }
        try {
            java.awt.Window w = javax.swing.SwingUtilities.getWindowAncestor(glCanvas);
            if (w != null && w.getGraphicsConfiguration() != null) {
                return w.getGraphicsConfiguration().getDevice();
            }
            if (glCanvas.getGraphicsConfiguration() != null) {
                return glCanvas.getGraphicsConfiguration().getDevice();
            }
        } catch (Exception e) {
            log.log(Level.FINE, "currentWindowGraphicsDevice: {0}", e.toString());
        }
        return null;
    }

    /**
     * Drop JOGL text objects without native {@code dispose()} — that call can
     * SIGSEGV after a screen change.
     */
    private void dropTextRenderersWithoutDispose() {
        renderer = null;
        spikeMarkerTextRenderer = null;
        GLContext ctx = glCanvas != null ? glCanvas.getContext() : null;
        if (ctx != null) {
            DrawGL.forgetContext(ctx);
        }
        DisplayMethod m = getDisplayMethod();
        if (m != null) {
            m.onGlContextUnreliable();
        }
    }

    public void removeGLEventListener(final GLEventListener listener) {
    }

    public void addGLEventListener(final GLEventListener listener) {
        System.out.println("addGLEventListener(" + listener + ")");
    }

    /**
     * calls repaint on the glCanvas
     */
    public void repaint() {
        if (glCanvas != null && !shouldSuppressGlForWindowGeometry()) {
            glCanvas.repaint();
        }
    }

    /**
     * calls repaint on the glCanvas
     *
     * @param tm time to repaint within, in ms
     */
    public void repaint(final long tm) {
        if (glCanvas != null && !shouldSuppressGlForWindowGeometry()) {
            glCanvas.repaint(tm);
        }
    }

    /**
     * Called on reshape of canvas. Determines which way the chip fits into the
     * display area optimally and calls for a new orthographic projection to
     * achieve this filling. Finally sets the viewport to the entire drawable
     * area.
     */
    @Override
    public void reshape(final GLAutoDrawable drawable, final int x, final int y, final int width, final int height) {
        getClipArea().setDirty();
        if (width <= 0 || height <= 0) {
            return;
        }
        final GL2 gl = drawable.getGL().getGL2();
        getZoom().applyProjection(gl);
        gl.glViewport(0, 0, width, height);
//        checkGLError(gl, glu, "at start of reshape");
//
//        gl.glLoadIdentity();
//        final int chipSizeX = chip.getSizeX();
//        final int chipSizeY = chip.getSizeY();
//        float newscale;
//        final float border = 0; // getBorderSpacePixels()*(float)height/width;
//        if (chipSizeY > chipSizeX) {
//            // chip is tall and skinny, so set scaleChipPixels2ScreenPixels by frame height/chip height
//            newscale = (height - border) / chipSizeY;
//            fillsVertically = true;
//            fillsHorizontally = false;
//            if ((newscale * chipSizeX) > width) { // unless it runs into left/right, then set to fill width
////                newscale = (width - border) / chipSizeX;
//                fillsHorizontally = true;
//                fillsVertically = false;
//            }
//        } else {
//            // chip is square or squat, so set scaleChipPixels2ScreenPixels by frame width / chip width
//            newscale = (width - border) / chipSizeX;
//            fillsHorizontally = true;
//            fillsVertically = false;
//            if ((newscale * chipSizeY) > height) {// unless it runs into top/bottom, then set to fill height
////                newscale = (height - border) / chipSizeY;
//                fillsVertically = true;
//                fillsHorizontally = false;
//            }
//        }
//        checkGLError(gl, glu, "before setDefaultProjection in reshape");
        repaint();
    }

    protected void set3dOrigin(final int x, final int y) {
        setOrigin3dy(y);
        setOrigin3dx(x);
        prefs.putInt("ChipCanvas.origin3dx", x);
        prefs.putInt("ChipCanvas.origin3dy", y);
    }

    /**
     * angle in degrees around x axis of 3d display
     *
     * @param anglex
     */
    public void setAnglex(final float anglex) {
        this.anglex = anglex;
        prefs.putFloat("ChipCanvas.anglex", anglex);
    }

    /**
     * angle in degrees around y axis of 3d display
     *
     * @param angley
     */
    public void setAngley(final float angley) {
        this.angley = angley;
        prefs.putFloat("ChipCanvas.angley", angley);
    }

    /**
     * Returns the actual graphics output view clipping area in model space
     * (chip pixel) coordinates. This clipping area is around the chip size by a
     * negative amount for left and bottom and a quantity larger than the chip
     * size for the right and top.
     *
     * This method is not synchronized.
     *
     * @return the clip area; only valid after display has been called.
     * @see #setDefaultProjection(com.jogamp.opengl.GL,
     * com.jogamp.opengl.GLAutoDrawable)
     */
    public Zoom.ClipArea getClipArea() {
        return getZoom().getClipArea();
    }

    /**
     * Chip-pixel X at the center of the current GL viewport (clip area). HUD
     * overlays should use this so they stay on-screen when the view is zoomed
     * or panned. Falls back to chip center if clip bounds are not ready.
     */
    public float getViewportCenterX() {
        Zoom.ClipArea a = getClipArea();
        float w = a.getWidth();
        if (w > 1e-3f) {
            return a.getLeft() + w * 0.5f;
        }
        return chip != null ? chip.getSizeX() / 2f : 0f;
    }

    /**
     * Chip-pixel Y at the center of the current GL viewport (clip area).
     */
    public float getViewportCenterY() {
        Zoom.ClipArea a = getClipArea();
        float h = a.getHeight();
        if (h > 1e-3f) {
            return a.getBottom() + h * 0.5f;
        }
        return chip != null ? chip.getSizeY() / 2f : 0f;
    }

    /**
     * Chip-pixel Y at a fraction of the current viewport height (0 bottom, 1
     * top). For HUD lines that sit near the top or bottom of the view.
     */
    public float getViewportYAtFraction(float fracFromBottom) {
        Zoom.ClipArea a = getClipArea();
        float h = a.getHeight();
        if (h > 1e-3f) {
            return a.getBottom() + h * fracFromBottom;
        }
        return chip != null ? chip.getSizeY() * fracFromBottom : 0f;
    }

    /**
     * Chip-pixel X at a fraction of the current viewport width (0 left, 1
     * right). HUD elements at the viewport edge (including the analog clock in
     * the left-bottom border) should use this rather than chip origin.
     */
    public float getViewportXAtFraction(float fracFromLeft) {
        Zoom.ClipArea a = getClipArea();
        float w = a.getWidth();
        if (w > 1e-3f) {
            return a.getLeft() + w * fracFromLeft;
        }
        return chip != null ? chip.getSizeX() * fracFromLeft : 0f;
    }

    /**
     * Chip-pixel HUD font size. {@code sizeAt346} is the size used on a 346-wide
     * chip (DAVIS346). Scales with {@link Chip2D#getSizeX()} so on-screen size
     * is similar across chips (a floor of 8 made DVS128 overlays huge).
     */
    public float overlayFontSize(float sizeAt346) {
        if (chip == null || chip.getSizeX() <= 0) {
            return Math.max(DrawGL.MIN_FONT_SIZE, sizeAt346);
        }
        return Math.max(DrawGL.MIN_FONT_SIZE, sizeAt346 * (chip.getSizeX() / 346f));
    }

    /**
     * Chip-space scale so HUD text drawn in chip pixels keeps the same on-screen
     * size as the unzoomed view. {@code unzoomedScale / currentScale}.
     */
    public float getHudChipScale() {
        float current = getScale();
        float unzoomed = getClipArea().getUnzoomedScale();
        if (current < 1e-6f || unzoomed < 1e-6f) {
            return 1f;
        }
        return unzoomed / current;
    }

    /**
     * Scale subsequent drawing around {@code anchor} so chip-pixel fonts do not
     * grow with zoom. Pair with {@link #endHudChipScale(GL2)}.
     */
    public void beginHudChipScale(GL2 gl, float anchorX, float anchorY) {
        gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
        gl.glPushMatrix();
        float s = getHudChipScale();
        if (Math.abs(s - 1f) < 1e-3f) {
            return;
        }
        gl.glTranslatef(anchorX, anchorY, 0);
        gl.glScalef(s, s, 1f);
        gl.glTranslatef(-anchorX, -anchorY, 0);
    }

    /**
     * Scale around the viewport center. Pair with {@link #endHudChipScale(GL2)}.
     */
    public void beginHudChipScale(GL2 gl) {
        beginHudChipScale(gl, getViewportCenterX(), getViewportCenterY());
    }

    public void endHudChipScale(GL2 gl) {
        gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
        gl.glPopMatrix();
    }

//    /**
//     * Border around chip in model space coordinate (chip pixels).
//     *
//     * @see #setDefaultProjection(com.jogamp.opengl.GL,
//     * com.jogamp.opengl.GLAutoDrawable)
//     * @see #getScale()
//     */
//    public class Borders {
//
//        /**
//         * Border space in chip pixel units around left/right and bottom/top of
//         * displayed chip pixel array. The total border is twice the individual
//         * <code>leftRight</code> or <code>bottomTop</code>.
//         */
//        public float leftRight = 0, bottomTop = 0;
//
//        public void set(float leftRight, float bottomTop) {
//            this.leftRight = leftRight;
//            this.bottomTop = bottomTop;
//        }
//    };
//
//    /**
//     * The actual borders in model space around the chip area.
//     */
//    private final Borders borders = new Borders();
//
//    /**
//     * Returns the actual borders in model space (chip pixels) around the drawn
//     * pixel array.
//     *
//     * This method is not synchronized.
//     *
//     * @return the borders; only valid after display has been called.
//     * @see #setDefaultProjection(com.jogamp.opengl.GL,
//     * com.jogamp.opengl.GLAutoDrawable)
//     */
//    public Borders getBorders() {
//        return borders;
//    }
//    /**
//     * Sets the projection matrix so that we get an orthographic projection that
//     * is the size of the glCanvas with z volume -ZCLIP to ZCLIP padded with extra
//     * space around the sides.
//     *
//     * @param g the GL context
//     * @param d the GLAutoDrawable glCanvas
//     */
//    protected void applyProjection(final GL2 g, final GLAutoDrawable d) {
//        /*
//         * void glOrtho(GLdouble left,
//         * GLdouble right,
//         * GLdouble bottom,
//         * GLdouble top,
//         * GLdouble near,
//         * GLdouble far)
//         */
//        checkGLError(g, glu, "at start of setDefaultProjection");
//        final int w = glCanvas.getWidth(), h = glCanvas.getHeight(); // w,h of screen
//
//        final int sx = chip.getSizeX(), sy = chip.getSizeY(); // chip size
//
//        if (sx == 0 || sy == 0) {
//            log.warning("zero sized chip for sizeX or sizeY; something is wrong. Did you forget to set the chip size in pixels in its constructor?");
//            return;
//        }
//        getZoom().applyZoomProjection(g);
////        checkGLError(g, glu, "before applyDefaultProjection");
////        g.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
////        g.glLoadIdentity(); // very important to load identity matrix here so this works after first resize!!!
////        g.glMatrixMode(GLMatrixFunc.GL_PROJECTION);
////        g.glLoadIdentity(); // very important to load identity matrix here so this works after first resize!!!
////
////        getClipArea().computeUnzoomedClipAreaAndScale();
////        g.glOrthof(getClipArea().left, getClipArea().right, getClipArea().bottom, getClipArea().top, ZCLIP, -ZCLIP);
////
////        g.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
////        log.info("set defaultprojection with clipArea=" + clipArea);
//    }
    /**
     * Shows selected pixel spike count by drawn circle
     */
    protected void showSpike(final GL2 gl) { // show selected pixel that user can hear
        if ((getRenderer() != null) && (getRenderer().getXsel() != -1) && (getRenderer().getYsel() != -1)) {
            showSpike(gl, getRenderer().getXsel(), getRenderer().getYsel(), getRenderer().getSelectedPixelEventCount());
        }
    }

    /**
     * draws a circle at pixel x,y of size+.5 radius. size is used to indicate
     * number of spikes in this 'frame'
     */
    protected void showSpike(final GL2 gl, final int x, final int y, int size) {
        // Color4f alpha=0 was invisible whenever GL_BLEND was left on (common after
        // texture/TextRenderer paths used by event-only ChipRendererDisplayMethod).
        final float scale = spikeMarkerScale;
        gl.glPushAttrib(GL2.GL_ENABLE_BIT | GL2.GL_COLOR_BUFFER_BIT | GL2.GL_CURRENT_BIT | GL2.GL_TEXTURE_BIT);
        try {
            gl.glDisable(GL.GL_DEPTH_TEST);
            gl.glDisable(GL.GL_BLEND);
            gl.glDisable(GL2.GL_ALPHA_TEST);
            gl.glDisable(GL.GL_TEXTURE_2D);
            gl.glBindTexture(GL.GL_TEXTURE_2D, 0);
            gl.glColor3f(0, 0, 1f);

            // Diameter grows with spike count: 0→1×, 1→2×, 2→3× base (was Math.max(size,2)
            // which kept 0/1/2 identical). Base radius is spikeMarkerScale chip pixels.
            float radius = (size + 1) * scale;
            final float maxRadius = chip.getMinSize() / 3f;
            if (radius > maxRadius) {
                radius = maxRadius;
            }

            gl.glPushMatrix();
            gl.glTranslatef(x + .5f, y + .5f, 0);
            selectedQuad = glu.gluNewQuadric();
            glu.gluQuadricDrawStyle(selectedQuad, GLU.GLU_FILL);
            // Filled disk so diameter change is obvious (thin ring growth is hard to see)
            glu.gluDisk(selectedQuad, 0, radius, 16, 1);
            glu.gluDeleteQuadric(selectedQuad);
            gl.glPopMatrix();

            final float fs = Math.max(1f, scale); // text offset in chip pixels
            if (spikeMarkerTextRenderer == null) {
                spikeMarkerTextRenderer = new TextRenderer(new Font("SansSerif", Font.PLAIN, SPIKE_MARKER_FONT_ATLAS), true, true);
                spikeMarkerTextRenderer.setUseVertexArrays(false);
            }
            final String label = x + "," + y;
            spikeMarkerTextRenderer.begin3DRendering();
            spikeMarkerTextRenderer.setColor(selectedPixelColor);
            spikeMarkerTextRenderer.draw3D(label, x + fs, y + fs, 0, spikeMarkerTextDrawScale);
            spikeMarkerTextRenderer.end3DRendering();
        } finally {
            gl.glPopAttrib();
        }

        checkGLError(gl, glu, "showSpike");

    }

    /**
     * Sets selected-pixel marker scale from {@link Chip2D#getMaxSize()} relative to
     * Davis346 (346). Called at construction and when chip size changes.
     */
    private void updateSpikeMarkerScale() {
        int max = (chip != null) ? chip.getMaxSize() : SPIKE_MARKER_REF_MAX_SIZE;
        if (max <= 0) {
            max = SPIKE_MARKER_REF_MAX_SIZE;
        }
        spikeMarkerScale = max / (float) SPIKE_MARKER_REF_MAX_SIZE;
        // TextRenderer font size is atlas pixels; draw3D scale yields chip-pixel height.
        spikeMarkerTextDrawScale = (SPIKE_MARKER_TEXT_CHIP_PX_REF * spikeMarkerScale) / SPIKE_MARKER_FONT_ATLAS;
        spikeMarkerTextRenderer = null; // recreate lazily (atlas size is fixed; reset anyway)
    }

    /**
     * Zoom around mouseChipPixel with absolute zoom factor
     *
     * @param chipPixel
     * @param zfac the absolute zoom factor
     */
    public void zoomAroundPoint(Point chipPixel, float zfac) {
        getZoom().setZoomAroundPoint(chipPixel, zfac);
    }

    /**
     * Zoom up so that chipPixel is centered in the view by some factor.
     *
     * @param chipPixel
     * @param zfac
     */
    public void zoomToCenter(Point chipPixel, float zfac) {
        getZoom().zoomToCenter(chipPixel, zfac);
    }

    /**
     * Zoom in around a point p so that this point remains at same position in
     * the screen canvas
     *
     * @param p
     */
    public void zoomInAround(Point p) {
        getZoom().zoomInAround(p);
        repaint(100);
    }

    /**
     * Zoom out around a point p so that this point remains at same position in
     * the screen canvas
     *
     * @param p
     */
    public void zoomOutAround(Point p) {
        getZoom().zoomOutAround(p);
        repaint(100);
    }

    /**
     * Clear all zooms to go to default view, with borders around the chip.
     *
     */
    public void unzoom() {
        getZoom().unzoom();
        if (displayMethod instanceof DisplayMethod3D) {
            ((DisplayMethod3D) displayMethod).unzoomToFitVolume();
        }
        repaint(100);
    }

    /**
     * Zoom so each chip pixel maps to one display pixel.
     * The current view center is kept.
     */
    public void zoomToPixels() {
        getZoom().zoomToPixels();
        repaint(100);
    }

    /**
     * Returns true if the view has been changed from default view
     * magnification.
     *
     * @return
     */
    public boolean isZoomed() {
        return getZoom().isZoomed();
    }

    /**
     * Updates the chip renderer and other internal parameters of the chip.
     *
     * @param o the source chip
     * @param arg the update argument, used to respond to Chip2D.EVENT_SIZEX
     * etc.
     */
    @Override
    public void update(final Observable o, final Object arg) {
        // if observable is a chip object and arg is a string size property then set a new scaleChipPixels2ScreenPixels
        if ((o == chip) && (arg instanceof String)) {
            if (arg.equals(Chip2D.EVENT_SIZEX) || arg.equals(Chip2D.EVENT_SIZEY)) {
                if (chip.getNumPixels() == 0) {
                    return;
                }
                ZCLIP = chip.getMaxSize();
                updateSpikeMarkerScale();
                unzoom();
            }
        }
        if (o instanceof Chip2D) {
            final Chip2D c = (Chip2D) o;
            setRenderer(c.getRenderer());
        }
    }

    public Chip2DRenderer getRenderer() {
        return chip.getRenderer();
    }

    public void setRenderer(final Chip2DRenderer renderer) {
        chip.setRenderer(renderer);
    }

    public ArrayList<DisplayMethod> getDisplayMethods() {
        return displayMethods;
    }

    public void setDisplayMethods(final ArrayList<DisplayMethod> displayMethods) {
        this.displayMethods = displayMethods;
    }

    /**
     * Returns minimum space around pixel array in screen pixels
     *
     * @return screen pixel size border
     */
    public int getBorderSpacePixels() {
        if (!is3DEnabled()) {
            return borderSpacePixels;
        } else {
            return BORDER3D;
        }
    }

    /**
     * Sets the border around the drawn pixel glCanvas. Adds more space at top
     * for DAVIS frame update bar.
     *
     * @param borderSpacePixels in screen pixels.
     */
    public void setBorderSpacePixels(final int borderSpacePixels) {
        this.borderSpacePixels = borderSpacePixels;
        insets.bottom = borderSpacePixels;
        int extratop = 0;
        if (chip != null && chip instanceof DavisBaseCamera) { // leave room for stats label for DAVIS
            extratop += (int) (chip.getSizeY() * 0.1f);
//            log.finest(String.format("adding extra %,d pixels top inset for DAVIS chip", extratop));
        }
        insets.top = borderSpacePixels + extratop;
        insets.left = borderSpacePixels;
        insets.right = borderSpacePixels;
        prefs.putInt("borderSpacePixels", this.borderSpacePixels);
    }

    /**
     * Returns the border insets around the chip display, These insets are in
     * screen pixels.
     *
     * @return the Insets
     */
    public Insets getBorderInsets() {
        return insets;
    }

    /**
     * Clips a Point to within the chip size. The point is modified to fit
     * within the size of the Chip2D.
     *
     * @param p a Point
     */
    public void clipPoint(final Point p) {
        if (p.x < 0) {
            p.x = 0;
        } else if (p.x > (getChip().getSizeX() - 1)) {
            p.x = getChip().getSizeX() - 1;
        }
        if (p.y < 0) {
            p.y = 0;
        } else if (p.y > (getChip().getSizeY() - 1)) {
            p.y = getChip().getSizeY() - 1;
        }
    }

    public ChipCanvas.Zoom getZoom() {
        return zoom;
    }

    public void setZoom(final ChipCanvas.Zoom zoom) {
        this.zoom = zoom;
    }

    /**
     * Chip fills glCanvas horizontally.
     *
     * @return the fillsHorizontally
     */
    public boolean isFillsHorizontally() {
        return fillsHorizontally;
    }

    /**
     * Chip fills glCanvas vertically.
     *
     * @return the fillsVertically
     */
    public boolean isFillsVertically() {
        return fillsVertically;
    }

    /**
     * Constructs a new Zoom for this instance. Used by DisplayMethods to create
     * their own Zoom view that is preserved.
     */
    public Zoom createZoom() {
        return new Zoom();
    }

    private class Vec extends Point2D.Float {

        public Vec(float x, float y) {
            super(x, y);
        }

        public Vec(Vec v) {
            super(v.x, v.y);
        }

        public Vec(Point p) {
            super(p.x, p.y);
        }

        public Vec add(Vec v) {
            return new Vec(this.x + v.x, this.y + v.y);
        }

        public Vec add(float dx, float dy) {
            return new Vec(this.x + dx, this.y + dy);
        }

        public Vec subtract(Vec v) {
            return new Vec(this.x - v.x, this.y - v.y);
        }

        public boolean isNonZero() {
            return Math.abs(x) >= 1 || Math.abs(y) >= 1;
        }

        public Vec clear() {
            setLocation(0, 0);
            return this;
        }

        @Override
        public String toString() {
            return String.format("Vec [%.2f,%.2f]", x, y);
        }

        private Vec negate() {
            return new Vec(-this.x, -this.y);
        }

    }

    /**
     * Encapsulates zooming the view
     */
    public class Zoom {

        final float ZOOM_STEP_RATIO = (float) Math.pow(2, 1. / 8);
        private float zoomFactor = 1, previousZoomFactor = 1; // >1 for zoom in, magnified, <1 but >0 for zoom out

        /**
         * The actual clipping box bounds for the default orthographic
         * projection.
         */
        final ClipArea clipArea = new ClipArea(); // invalid at first, need to run computeUnzoomedClipAreaAndScale before using
//        ClipArea zoomedClipArea = new ClipArea(); // invalid at first, need to run computeUnzoomedClipAreaAndScale before using

        /**
         * The translation from center point currently applied
         */
        private Vec panPx = new Vec(0, 0);

        /**
         * Temporary drag vector applied during drag
         */
        private Vec dragPx = new Vec(0, 0);

        /**
         * The most recent mouse location for zoom as fraction of drawable
         * screen width and height. Computed on mouse event to get the current
         * value from screen pixel location
         */
        private final Vec mouseFrac = new Vec(.5f, .5f);

        /**
         * Flag set true to freeze the pan into the zoom clip window, so that
         * zooming around a point makes sense
         */
        private boolean erasePan = false;

        /**
         * Center point of view in pixels
         */
        private final Point centerChipPixel = new Point();  // where in chip pixels the view is centered, e.g. could be corner of chip is center of display.

        private Point currentZoomChipPixel = null; // last chip pixel we zoomed around, this can be different from centerChipPixel
        // when we zoom, we want the pixel under mouse to not move

        private void zoomToCenter(Point chipPixel, float zfac) {
            unzoom();
            setZoomAroundPoint(getZoom().centerChipPixel, zfac);
            getZoom().getClipArea().computeBounds();
            Vec chPx = new Vec(chipPixel);
            Vec cenPx = new Vec(getZoom().centerChipPixel);
            Vec diff = cenPx.subtract(chPx);
            getZoom().getClipArea().panFromCurrentBy(diff);
        }

        /**
         * Orthographic projection clipping area. The left, right, bottom, top
         * are the chip pixel coordinates at the corresponding edges of the
         * display. If there is space outside the chip on the left, for example,
         * left will be negative. If there is space on the right, then right
         * will be greater than the chip dim. If the view is zoomed up on part
         * of the chip, the l,r,b,t values will be inside the chip dimensions.
         * The aspect ratio of width/height of ClipArea must match the AR of the
         * drawable area.
         *
         * If the view is unzoomed, there is default insets space on each
         * border.
         */
        public class ClipArea {

            private boolean dirty = true;

            private void setDirty() {
                dirty = true;
            }

            private boolean isDirty() {
                return dirty;
            }

            private void clearDirty() {
                dirty = false;
            }

            /**
             * the number of screen pixels for one chip pixel.
             *
             * @see #getScale()
             */
            private float zoomedScreenPixelsPerChipPixelScale = 1;
            /**
             * The unzoomed scale, multiplied by scaling of zoom to result in
             * zoomedScreenPixelsPerChipPixelScale.
             */
            private float unzoomedScreenPixelsPerChipPixelScale = 1;

            /**
             * This clipping area is around the chip size by a negative amount
             * for left and bottom and a quantity larger than the chip size for
             * the right and top.
             */
            private float left = 0;
            /**
             * This clipping area is around the chip size by a negative amount
             * for left and bottom and a quantity larger than the chip size for
             * the right and top.
             */
            private float right = 0;
            /**
             * This clipping area is around the chip size by a negative amount
             * for left and bottom and a quantity larger than the chip size for
             * the right and top.
             */
            private float bot = 0;
            /**
             * This clipping area is around the chip size by a negative amount
             * for left and bottom and a quantity larger than the chip size for
             * the right and top.
             */
            private float top = 0;

            @Override
            public String toString() {
                return String.format("ClipArea  px=%s (w=%.1f h=%.1f, l=%.1f, r=%.1f, b=%.1f, t=%.1f)",
                        currentZoomChipPixel,
                        getWidth(), getHeight(), getLeft(), getRight(), getBottom(), getTop()
                );
            }

            void set(float left, float right, float bottom, float top) {
                this.left = left;
                this.right = right;
                this.bot = bottom;
                this.top = top;
            }

            void panFromCurrentBy(float dx, float dy) {
                this.setLeft(this.getLeft() + dx);
                this.setRight(this.getRight() + dx);
                this.setBottom(this.getBottom() + dy);
                this.setTop(this.getTop() + dy);
            }

            void panFromCurrentBy(Vec p) {
                ClipArea.this.panFromCurrentBy(-p.x, -p.y);
            }

            public float getWidth() {
                return right - left;
            }

            public float getHeight() {
                return top - bot;
            }

            public float getArea() {
                return getWidth() * getHeight();
            }

            private float getScale() {
                return isZoomed() ? zoomedScreenPixelsPerChipPixelScale : unzoomedScreenPixelsPerChipPixelScale;
            }

            /**
             * Screen pixels per chip pixel for the default (unzoomed) view.
             */
            public float getUnzoomedScale() {
                return unzoomedScreenPixelsPerChipPixelScale;
            }

            /**
             * Computes the tricky orthographic clip area for the view for
             * unzoomed or zoomed projection
             */
            private void computeBounds() {
                if (glCanvas == null || chip == null) {
                    log.severe("null drawable or chip");
                    return;
                }
                if (chip.getNumPixels() == 0) {
                    // Observer unzoom on EVENT_SIZEX can run before sizeY is set.
                    log.fine("chip is not initialized yet; clip bounds deferred until size is set");
                    return;
                }
                if (glCanvas.getWidth() <= 0 || glCanvas.getHeight() <= 0) {
                    return;
                }
                if (currentZoomChipPixel == null) {
                    currentZoomChipPixel = new Point(chip.getCenterPixel());
                }

                if (getClipArea().isDirty()) {
                    if (!isZoomed()) {
                        // Rebuild default view, then apply pan bookkeeping.
                        computeUnzoomedBounds();
                        Vec totalPan = panPx.add(dragPx);
                        // panFromCurrentBy(Vec) negates; use float form so drag-right moves content with mouse.
                        panFromCurrentBy(-totalPan.x, -totalPan.y);
                        previousZoomFactor = 1;
                    } else {
                        // Incremental zoom around mouse. Prior pan is already baked into left/right/bot/top.
                        // Do not re-apply panPx here: while zoomed, pan is applied directly in mouseDragged.
                        // Clearing pan bookkeeping avoids double-applying if we later return to unzoomed.
                        computeAdditionalZoom();
                        // Uniform zoom can still leave clip AR ≠ canvas AR (legacy inset mix, window
                        // reshape). Square chip pixels require clipW/clipH == canvasW/canvasH.
                        matchClipAspectToCanvas();
                        if (panPx.isNonZero()) {
                            panPx.clear();
                        }
                    }
                    computeCenterPixel();
                    final float scalex = (float) glCanvas.getWidth() / (getWidth());
                    final float scaley = (float) glCanvas.getHeight() / getHeight();
                    zoomedScreenPixelsPerChipPixelScale = (scalex + scaley) / 2;
                    clearDirty();
                }
                log.fine(getZoom().toString());
            }

            private void computeAdditionalZoom() {
                final float zoomChangedFactor = zoomFactor / previousZoomFactor;
                if (Math.abs(zoomChangedFactor - 1) < 1e-2) {
                    return;
                }
                // zoomed view Inset no longer applied to view
                // find the CURRENT relative fraction of clip area that the
                // mouse position is in chip pixels and zoom clip area aournd that point
                // clip area width and height in chip pixels
                // mouse location as fraction of clip/display area x and y.
                // **** Important to do this before we manipulate the clip window!
                // mouseFrac is computed in getPixelFromMousePoint
                float fx = mouseFrac.x, fy = mouseFrac.y;

// the view should be zoomed so that after zoom fx and fy remain the same
                if (getArea() == 0) {
                    log.warning("clip area has zera area, cannot zoom");
                    return;
                }
                // Clip size is already in chip pixels and already includes the unzoomed
                // letterbox. Do not add screen-pixel insets here: they are a different unit,
                // and top inset is larger than left/right (DAVIS stats bar), so each zoom
                // step would shrink height more than width (tall rectangles at high zoom).
                final float clipw = getWidth();
                final float cliph = getHeight();

                float zfac1 = (zoomChangedFactor - 1) / zoomChangedFactor; // zfac=2 gives .5, zfac=.5 gives -1

                // Now tricky part, change the boundaries so that 
                // the mouseFrac pixel stays at same fractional position on screen
                left = left + fx * clipw * zfac1;  // move left more positive to zoom in (inout>0), more negative to zoom out (input<0)
                right = right - (1 - fx) * clipw * zfac1;
                bot = bot + fy * cliph * zfac1;
                top = top - (1 - fy) * cliph * zfac1;

                previousZoomFactor = zoomFactor;
                log.fine(String.format("zoomed around frac pos [%.2f, %.2f]", fx, fy));
//                    panFromCurrentBy(panPx.add(dragPx));
            }

            /**
             * Force orthographic clip aspect ratio to match the GL canvas so
             * chip pixels stay square. Keeps the clip center; uses the average
             * of current X/Y scales so neither axis jumps.
             */
            private void matchClipAspectToCanvas() {
                final int canw = glCanvas.getWidth();
                final int canh = glCanvas.getHeight();
                final float clipW = getWidth();
                final float clipH = getHeight();
                if (canw <= 0 || canh <= 0 || clipW <= 0 || clipH <= 0) {
                    return;
                }
                final float canvasAR = (float) canw / (float) canh;
                final float clipAR = clipW / clipH;
                if (Math.abs(clipAR - canvasAR) / canvasAR < 1e-4f) {
                    return;
                }
                final float scale = 0.5f * (canw / clipW + canh / clipH);
                final float newW = canw / scale;
                final float newH = canh / scale;
                final float cx = (left + right) * 0.5f;
                final float cy = (bot + top) * 0.5f;
                set(cx - newW * 0.5f, cx + newW * 0.5f, cy - newH * 0.5f, cy + newH * 0.5f);
            }

            private void computeUnzoomedBounds() {
                final int canw = glCanvas.getWidth(), canh = glCanvas.getHeight(); // w,h of screen
                final int chw = chip.getSizeX(), chh = chip.getSizeY(); // chip size
                // compute the unzoomed with insets clip window first
                float newscale;
                if (chh > chw) {
                    // chip is tall and skinny, so set scaleChipPixels2ScreenPixels by frame height/chip height
                    newscale = (float) (canh - insets.top - insets.bottom) / chh;
                    fillsVertically = true;
                    fillsHorizontally = false;
                    if ((newscale * chw) > canw) { // unless it runs into left/right, then set to fill width
//                newscale = (width - border) / chipSizeX;
                        fillsHorizontally = true;
                        fillsVertically = false;
                    }
                } else {
                    // chip is square or squat, so set scaleChipPixels2ScreenPixels by frame width / chip width
                    newscale = (float) (canw - insets.left - insets.right) / chw;
                    fillsHorizontally = true;
                    fillsVertically = false;
                    if ((newscale * chh) > canh) {// unless it runs into top/bottom, then set to fill height
//                newscale = (height - border) / chipSizeY;
                        fillsVertically = true;
                        fillsHorizontally = false;
                    }
                }
                // sets the clipping volume so that the volume is clipped
                // according to whether the window is tall (ar>1)
                // or wide (ar<1).
                float glScale;
                if (isFillsHorizontally()) { // tall, chip fills horizontally
                    glScale = ((float) canw - (insets.left + insets.right)) / chw; // chip pix to screen pix scaling in horizontal&vert direction,
                    //  i.e. one glScale is one chip pixel in screen pixels
                    float lrborder = (insets.left + insets.right) / 2 / glScale; // l,r border in model coordinates
                    if (lrborder <= 0) {
                        lrborder = 1;
                    }
                    float leftoverY = ((canh / glScale) - chh) / 2; // leftover y in model coordinates that makes up vertical border
                    if (leftoverY <= 0) {
                        leftoverY = 1;
                    }
                    set(-lrborder, chw + lrborder, -leftoverY, chh + leftoverY);
                } else { // wide, chip fill vertically
                    glScale = ((float) canh - (insets.top + insets.bottom)) / chh; // total scale from screen pixels chip pixels, one glScale is one chip pixel in screen pixels
                    float btop = insets.top / glScale; // b is generic border in chip pixels
                    float bbot = insets.bottom / glScale; // b is generic border in chip pixels
                    if (bbot <= .5f) {
                        bbot = 1;
                    }
                    if (btop <= .5f) {
                        btop = 1;
                    }
                    float leftoverX = ((canw / glScale) - chw) / 2; // total leftover x in model coordinates that makes up horizontal border
                    if (leftoverX <= 0) {
                        leftoverX = 1;
                    }
                    set(-leftoverX, chw + leftoverX, -bbot, chh + btop);
                }
                unzoomedScreenPixelsPerChipPixelScale = glScale;
                // at this point the clip window is exactly the default unzoomed view, it has borders either on l/r or b/t
            }

            /**
             * Zoom around chipPixel with absolute zoom factor zfac
             *
             * @param chipPixel, if null zoom around middle of chip
             * @param zfac the absolute zoom factor
             */
            private void setZoomPointAndScale(Point chipPixel, float zfac) {
                if (chipPixel == null) {
                    chipPixel = centerChipPixel;
                }
                currentZoomChipPixel = chipPixel;
                setZoomFactor(zfac);
                getClipArea().setDirty();
            }

            private void computeCenterPixel() {
                centerChipPixel.setLocation((getRight() + getLeft()) / 2, (getTop() + getBottom()) / 2);
            }

            /**
             * @return the left
             */
            public float getLeft() {
                return left;
            }

            /**
             * @param left the left to set
             */
            public void setLeft(float left) {
                this.left = left;
            }

            /**
             * @return the right
             */
            public float getRight() {
                return right;
            }

            /**
             * @param right the right to set
             */
            public void setRight(float right) {
                this.right = right;
            }

            /**
             * @return the bottom
             */
            public float getBottom() {
                return bot;
            }

            /**
             * @param bottom the bottom to set
             */
            public void setBottom(float bottom) {
                this.bot = bottom;
            }

            /**
             * @return the top
             */
            public float getTop() {
                return top;
            }

            /**
             * @param top the top to set
             */
            public void setTop(float top) {
                this.top = top;
            }

        }

        public String toString() {
            return String.format("Zoom: fact=%.2f, pan=%s, drag=%s, clipArea=%s", getZoomFactor(), panPx, dragPx, getClipArea());
        }

        public void applyProjection(final GL2 gl) {
            if (getClipArea().isDirty()) {
                getClipArea().computeBounds();
            }
            checkGLError(gl, glu, "before applyZoomProjection");

            gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
            gl.glLoadIdentity();
            gl.glMatrixMode(GLMatrixFunc.GL_PROJECTION);
            gl.glLoadIdentity();
            // Reused GLCanvas can display before the new AEChip has a size; glOrtho(0,0,0,0)
            // is undefined and some drivers then draw nothing until restart.
            if (getClipArea().getWidth() > 0 && getClipArea().getHeight() > 0) {
                gl.glOrtho(getClipArea().getLeft(),
                        getClipArea().getRight(),
                        getClipArea().getBottom(),
                        getClipArea().getTop(),
                        ZCLIP, -ZCLIP);
            }
            gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);

            checkGLError(gl, glu, "after applyZoomProjection");
        }

        /**
         * Sets the point and scale for subsequent zoom around mouseChipPixel
         * with absolute zoom factor zfac
         *
         * @param chipPixel
         * @param zfac the absolute zoom factor
         *
         */
        private void setZoomAroundPoint(Point chipPixel, float zfac) {
            if (chipPixel == null) {
                log.warning("null mouse point, will not zoom");
                return;
            }
            log.fine(String.format("zooming on %s with zoom factor %.1f", chipPixel, zfac));

            getClipArea().setZoomPointAndScale(chipPixel, zfac);
        }

        private void clearPan() {
            panPx.clear();
            dragPx.clear();
        }

        /**
         * zoom in out by depending on inout sign, >1 for in/magnify, <0 for
         * out, 0 to pan
         *
         * @param inout + for in - for out 0 to pan with mouse, value does not
         * matter, only sign
         */
        private void changeZoomFactorByFactor(float factor) {
            setZoomFactor(zoomFactor * factor);
            log.fine(String.format("new zoomFactor=%.2f", zoomFactor));
        }

        private void zoomInAround(Point p) {
            changeZoomFactorByFactor(ZOOM_STEP_RATIO);
            if (p != null) {
                getZoom().setZoomAroundPoint(getPixelFromMousePoint(p), getZoomFactor());
            } else {
                getZoom().setZoomAroundPoint(getZoom().centerChipPixel, getZoomFactor());
            }
        }

        private void zoomOutAround(Point p) {
            changeZoomFactorByFactor(1 / ZOOM_STEP_RATIO);
            if (p != null) {
                getZoom().setZoomAroundPoint(getPixelFromMousePoint(p), getZoomFactor());
            } else {
                getZoom().setZoomAroundPoint(getZoom().centerChipPixel, getZoomFactor());
            }
        }

        private void unzoom() {
            log.fine("unzooming");
            clearPan();
            setZoomFactor(1);
            getZoom().previousZoomFactor=1;
            set3dOrigin(0, 0);
            clipArea.setDirty();
            clipArea.computeBounds();
//            zoomedClipArea.computeBounds();
        }

        /**
         * Magnify so one chip pixel covers one display pixel.
         * Display pixels are the GL surface size when the canvas is realized,
         * otherwise AWT canvas pixels. The view center is kept.
         */
        private void zoomToPixels() {
            if (glCanvas == null || chip == null || chip.getNumPixels() == 0) {
                return;
            }
            final int canw = glCanvas.getWidth();
            final int canh = glCanvas.getHeight();
            if (canw <= 0 || canh <= 0) {
                return;
            }
            if (getClipArea().isDirty() || getClipArea().getWidth() <= 0f || getClipArea().getHeight() <= 0f) {
                getClipArea().computeBounds();
            }
            if (getClipArea().getWidth() <= 0f || getClipArea().getHeight() <= 0f) {
                return;
            }
            final float cx = (getClipArea().getLeft() + getClipArea().getRight()) * 0.5f;
            final float cy = (getClipArea().getBottom() + getClipArea().getTop()) * 0.5f;

            int displayW = glCanvas.getSurfaceWidth();
            int displayH = glCanvas.getSurfaceHeight();
            if (displayW <= 0 || displayH <= 0) {
                displayW = canw;
                displayH = canh;
            }
            // Framebuffer pixels per AWT pixel. 1 on a 100% display.
            final float devicePerLogical = 0.5f * ((float) displayW / canw + (float) displayH / canh);
            if (devicePerLogical < 1e-6f) {
                return;
            }
            // Clip size in chip pixels equals the framebuffer size, so GL maps
            // one chip pixel onto one display pixel. Aspect matches the canvas.
            final float clipW = canw * devicePerLogical;
            final float clipH = canh * devicePerLogical;

            // Refresh the bordered-view scale, then replace that clip with 1:1.
            getClipArea().computeUnzoomedBounds();
            final float unzoomedScale = getClipArea().unzoomedScreenPixelsPerChipPixelScale;
            getClipArea().set(cx - clipW * 0.5f, cx + clipW * 0.5f, cy - clipH * 0.5f, cy + clipH * 0.5f);

            final float logicalScale = 1f / devicePerLogical;
            getClipArea().zoomedScreenPixelsPerChipPixelScale = logicalScale;

            float z = unzoomedScale > 1e-6f ? logicalScale / unzoomedScale : 1f;
            // setZoomFactor snaps |z-1|<1e-3 to 1, and isZoomed() then rebuilds the
            // bordered view on the next paint. Stay just off 1 so this clip is kept.
            if (Math.abs(z - 1f) <= 1e-3f) {
                z = z >= 1f ? 1.002f : 0.998f;
            }
            zoomFactor = z;
            previousZoomFactor = z;
            clearPan();
            currentZoomChipPixel = new Point(Math.round(cx), Math.round(cy));
            getClipArea().computeCenterPixel();
            getClipArea().clearDirty();
            log.fine(String.format("zoom to pixels: 1 display px/chip px (%.3f canvas px), zoomFactor=%.3f",
                    logicalScale, z));
        }

        /**
         * If zoomed, then the border insets do not apply to view
         *
         * @return true if zoomFactor!=1
         */
        public boolean isZoomed() {
            return Math.abs(zoomFactor - 1) > 1e-3; // account for possible rounding during zoom in/out
        }

        /**
         * @return the clipArea
         */
        public ClipArea getClipArea() {
            ClipArea area = clipArea; //isZoomed() ? zoomedClipArea : clipArea;
            return area;
        }

        private void computeMouseFrac(Point p) {
            if (glCanvas == null || p == null) {
                mouseFrac.setLocation(0.5f, 0.5f);
                return;
            }
            final int w = glCanvas.getWidth();
            final int h = glCanvas.getHeight();
            if (w <= 0 || h <= 0) {
                mouseFrac.setLocation(0.5f, 0.5f);
                return;
            }
            mouseFrac.setLocation((float) p.x / w, 1 - (float) p.y / h);
        }

        /**
         * @return the zoomFactor
         */
        public float getZoomFactor() {
            return zoomFactor;
        }

        /**
         * @param zoomFactor the zoomFactor to set, rounds close to 1 to 1
         */
        public void setZoomFactor(float zoomFactor) {
            if (Math.abs(zoomFactor - 1) < 1e-3) {
                zoomFactor = 1; // deal with rounding
            }
            this.zoomFactor = zoomFactor;
        }

    }

    /**
     * Draws the annotations for a filter including the annotations for enclosed
     * filters
     *
     * @param f the filter to annotate
     * @param a the corresponding annotator (usually the same filter)
     * @param drawable the drawing context
     */
    private void drawAnnotationsIncludingEnclosed(final EventFilter f, final FrameAnnotater a,
            final GLAutoDrawable drawable) {
        try {
            a.annotate(drawable);
        } catch (final RuntimeException e) {
            log.warning("caught " + e + " when annotating with " + a);
            e.printStackTrace();
        }
        if ((f.getEnclosedFilter() != null) && (f.getEnclosedFilter() instanceof FrameAnnotater)) {
            final EventFilter f2 = f.getEnclosedFilter();
            final FrameAnnotater a2 = (FrameAnnotater) f2;
            if (a2.isAnnotationEnabled()) {
                drawAnnotationsIncludingEnclosed(f2, (FrameAnnotater) f2, drawable);
            }
        }
        if (f.getEnclosedFilterChain() != null) {
            for (final EventFilter f2 : f.getEnclosedFilterChain()) {
                if ((f2 != null) && (f2 instanceof FrameAnnotater)) {
                    final FrameAnnotater a2 = (FrameAnnotater) f2;
                    if (a2.isAnnotationEnabled()) {
                        drawAnnotationsIncludingEnclosed(f2, a2, drawable);
                    }
                }
            }
        }
    }

    /**
     * First, calls annotate(GLAutoDrawable) for all FrameAnnotators that have
     * been added explicitly to the current DisplayMethod. Then it calls
     * annotate on all FilterChain filters with that implement FrameAnnotator
     * and that are enabled for the Chip2D.
     *
     * @param drawable the context
     */
    protected void annotate(final GLAutoDrawable drawable) {

        if (!annotationEnabled) {
            return;
        }
        if (shouldSkipChipDisplay()) {
            return;
        }
        if (getDisplayMethod() == null) {
            return;
        }
        if (getDisplayMethod().getAnnotators() == null) {
            return;
        }

        for (final FrameAnnotater a : getDisplayMethod().getAnnotators()) {
            a.annotate(drawable);
        }

        if (chip instanceof AEChip) {
            if (((AEChip) chip).getAeViewer() != null) {
                aeViewer = ((AEChip) chip).getAeViewer();
            }
            if (aeViewer != null && aeViewer.getPlayerControls() != null
                    && (aeViewer.getPlayerControls().isSliderBeingAdjusted()
                    || ((aeViewer.getPlayMode() == PlayMode.PLAYBACK) && !(aeViewer.getAePlayer().isPlayingForwards())))) {
                return;
            }
        }
        final FilterChain chain = ((AEChip) chip).getFilterChain();
        if (chain != null) {
            for (final EventFilter f : chain) {
                if (!f.isAnnotationEnabled()) {
                    continue;
                }
                final FrameAnnotater a = (FrameAnnotater) f;
                drawAnnotationsIncludingEnclosed(f, a, drawable);
            }
        }

    }

    /**
     * Utility method to check for GL errors. Prints stacked up errors up to a
     * limit.
     *
     * @param g the GL context
     * @param glu the GLU used to obtain the error strings
     * @param msg an error message to log to e.g., show the context
     */
    public void checkGLError(final GL2 g, final GLU glu, final String msg) {
        if (g == null) {
            log.warning("called checkGLError with null graphics");
            return;
        }
        if (glu == null) {
            log.warning("called checkGLError with null glu");
            return;
        }
        if (g.getContext() == null) {
            log.warning("GL context for graphics is null, cannot check error");
            return;
        }
        int error = g.glGetError();
        int nerrors = 3;
        while ((error != GL.GL_NO_ERROR) && (nerrors-- != 0)) {
            final StackTraceElement[] trace = Thread.currentThread().getStackTrace();
            if (trace.length > 1) {
                final String className = trace[2].getClassName();
                final String methodName = trace[2].getMethodName();
                final int lineNumber = trace[2].getLineNumber();
                log.warning("GL error number " + error + " " + glu.gluErrorString(error) + " : " + msg + " at "
                        + className + "." + methodName + " (line " + lineNumber + ")");
                if (error == GL.GL_OUT_OF_MEMORY) {
                    net.sf.jaer.util.MemoryDiagnostics.logSummaryRateLimited(log,
                            "GL_OUT_OF_MEMORY (GPU/native) during rendering:");
                }
            } else {
                log.warning("GL error number " + error + " " + glu.gluErrorString(error) + " : " + msg);
            }
            // Thread.dumpStack();
            error = g.glGetError();
        }
    }

    public float getOrigin3dx() {
        return origin3dx;
    }

    public void setOrigin3dx(final float origin3dx) {
        this.origin3dx = origin3dx;
    }

    public float getOrigin3dy() {
        return origin3dy;
    }

    public void setOrigin3dy(final float origin3dy) {
        this.origin3dy = origin3dy;
    }

    /*
     * Copy the frame buffer into the BufferedImage. The data needs to
     * be flipped top to bottom because the origin is the lower left in
     * OpenGL, but is the upper right in Java's BufferedImage format.
     * This method should be called inside the rendering display method.
     *
     * @param d the glCanvas we are drawing in.
     */
    void grabImage(final GLAutoDrawable d) {
        final GL2 gl = d.getGL().getGL2();
        final int width = d.getSurfaceWidth();
        final int height = d.getSurfaceHeight();

        // Allocate a buffer for the pixels
        final ByteBuffer rgbData = Buffers.newDirectByteBuffer(width * height * 3);

        // Set up the OpenGL state.
        gl.glReadBuffer(GL.GL_FRONT);
        gl.glPixelStorei(GL.GL_PACK_ALIGNMENT, 1);

        // Read the pixels into the ByteBuffer
        gl.glReadPixels(0, 0, width, height, GL.GL_RGB, GL.GL_UNSIGNED_BYTE, rgbData);

        // Allocate space for the converted pixels
        final int[] pixelInts = new int[width * height];

        // Convert RGB bytes to ARGB ints with no transparency. Flip
        // imageOpenGL vertically by reading the rows of pixels in the byte
        // buffer in reverse - (0,0) is at bottom left in OpenGL.
        int p = width * height * 3; // Points to first byte (red) in each row.
        int q; // Index into ByteBuffer
        int i = 0; // Index into target int[]
        final int bytesPerRow = width * 3; // Number of bytes in each row

        for (int row = height - 1; row >= 0; row--) {
            p = row * bytesPerRow;
            q = p;
            for (int col = 0; col < width; col++) {
                final int iR = rgbData.get(q++);
                final int iG = rgbData.get(q++);
                final int iB = rgbData.get(q++);

                pixelInts[i++] = ((0xFF000000) | ((iR & 0xFF) << 16) | ((iG & 0xFF) << 8) | (iB & 0xFF));
            }
        }

        // Set the data for the BufferedImage
        if ((getImageOpenGL() == null) || (getImageOpenGL().getWidth() != width)
                || (getImageOpenGL().getHeight() != height)) {
            imageOpenGL = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        }
        getImageOpenGL().setRGB(0, 0, width, height, pixelInts, 0, width);
    }

    public BufferedImage getImageOpenGL() {
        return imageOpenGL;
    }

    public GLUT getGlut() {
        return glut;
    }

    /**
     * gets the chip we are rendering for. Subclasses or display methods can use
     * this to access the chip object.
     *
     * @return the chip
     */
    public Chip2D getChip() {
        return chip;
    }

    public void setChip(final Chip2D chip) {
        this.chip = chip;
    }

    @Override
    public void dispose(final GLAutoDrawable arg0) {
        log.fine("disposing " + arg0);
        disposeGlTextResources();
    }

    /**
     * Frees JOGL {@link TextRenderer} glyph textures for this canvas's GL
     * context. Requires that context to be current. Idempotent.
     */
    private void disposeGlTextResources() {
        DrawGL.disposeCurrentContextRenderers();
        if (renderer != null) {
            try {
                renderer.dispose();
            } catch (RuntimeException e) {
                log.log(Level.FINE, "ChipCanvas TextRenderer.dispose: {0}", e.toString());
            }
            renderer = null;
        }
        if (spikeMarkerTextRenderer != null) {
            try {
                spikeMarkerTextRenderer.dispose();
            } catch (RuntimeException e) {
                log.log(Level.FINE, "spike-marker TextRenderer.dispose: {0}", e.toString());
            }
            spikeMarkerTextRenderer = null;
        }
    }

    /**
     * Makes {@code canvas}'s context current if needed, then
     * {@link #disposeGlTextResources()}.
     */
    private void disposeGlTextResourcesOnCanvas(final GLCanvas canvas) {
        if (canvas == null) {
            return;
        }
        final GLContext ctx = canvas.getContext();
        if (ctx == null) {
            return;
        }
        final GLContext previous = GLContext.getCurrent();
        boolean madeCurrent = false;
        try {
            if (previous != ctx) {
                ctx.makeCurrent();
                madeCurrent = true;
            }
            disposeGlTextResources();
        } catch (GLException e) {
            DrawGL.forgetContext(ctx);
            log.log(Level.FINE, "GL TextRenderer dispose skipped: {0}", e.toString());
        } finally {
            if (madeCurrent) {
                try {
                    ctx.release();
                } catch (GLException e) {
                    log.log(Level.FINE, "GLContext.release: {0}", e.toString());
                }
                if (previous != null && previous != ctx) {
                    try {
                        previous.makeCurrent();
                    } catch (GLException e) {
                        log.log(Level.FINE, "restore GLContext: {0}", e.toString());
                    }
                }
            }
        }
    }

    /**
     * Detaches this ChipCanvas from its {@link GLCanvas} without destroying the
     * native drawable. Used when switching AEChips so the same GLCanvas can be
     * reused — creating a second realized GLCanvas crashes some GPU drivers
     * during {@code SetPixelFormat} (Intel Arc {@code igxelpgicd64.dll}).
     *
     * @return the detached GLCanvas, or null
     */
    public GLCanvas detachGlCanvas() {
        final GLCanvas c = glCanvas;
        if (c == null) {
            return null;
        }
        log.fine("detaching GLCanvas (keeping native drawable) " + c);
        try {
            c.removeGLEventListener(this);
        } catch (final Exception e) {
            log.log(Level.WARNING, "removeGLEventListener during detachGlCanvas: " + e, e);
        }
        if (zoomMouseAdaptor != null) {
            try {
                c.removeMouseListener(zoomMouseAdaptor);
                c.removeMouseMotionListener(zoomMouseAdaptor);
            } catch (final Exception e) {
                log.log(Level.WARNING, "remove mouse listeners during detachGlCanvas: " + e, e);
            }
            zoomMouseAdaptor = null;
        }
        // Filters (MLPNoiseFilter, EventFilter2DMouseAdaptor, …) add themselves to
        // this GLCanvas. After glCanvas=null they still receive mouseMoved and NPE.
        for (MouseListener l : c.getMouseListeners()) {
            c.removeMouseListener(l);
        }
        for (MouseMotionListener l : c.getMouseMotionListeners()) {
            c.removeMouseMotionListener(l);
        }
        for (MouseWheelListener l : c.getMouseWheelListeners()) {
            c.removeMouseWheelListener(l);
        }
        glCanvas = null;
        return c;
    }

    /**
     * Destroys the native OpenGL drawable. Call on the EDT only when the
     * GLCanvas will not be reused (e.g. viewer shutdown). Prefer
     * {@link #detachGlCanvas()} + {@link #setGlCanvasToAdopt(GLCanvas)} on AEChip switch.
     */
    public void destroy() {
        if (glCanvas == null) {
            return;
        }
        log.fine("destroying GLCanvas " + glCanvas);
        disposeGlTextResourcesOnCanvas(glCanvas);
        try {
            glCanvas.removeGLEventListener(this);
        } catch (final Exception e) {
            log.log(Level.WARNING, "removeGLEventListener during ChipCanvas.destroy: " + e, e);
        }
        if (zoomMouseAdaptor != null) {
            try {
                glCanvas.removeMouseListener(zoomMouseAdaptor);
                glCanvas.removeMouseMotionListener(zoomMouseAdaptor);
            } catch (final Exception e) {
                log.log(Level.WARNING, "remove mouse listeners during destroy: " + e, e);
            }
            zoomMouseAdaptor = null;
        }
        try {
            glCanvas.destroy();
        } catch (final Exception e) {
            log.log(Level.WARNING, "GLCanvas.destroy failed: " + e, e);
        }
        glCanvas = null;
    }

    private static boolean checkedRetinaDisplay = false;
    private static boolean hasRetinaDisplayTrue = false;

    /**
     * hack from
     * https://bulenkov.com/2013/06/23/retina-support-in-oracle-jdk-1-7/ used to
     * multiply mouse coordinates by two in case of retina display; see
     * http://forum.lwjgl.org/index.php?topic=5084.0
     *
     * @return true if running on platform with retina display. Value is cached
     * in VM to avoid runtime cost penalty of multiple calls.
     */
    public static boolean hasAppleRetinaDisplay() {
        if (checkedRetinaDisplay) {
            return hasRetinaDisplayTrue;
        }
        checkedRetinaDisplay = true;
        //other OS and JVM specific checks...
        GraphicsEnvironment env = GraphicsEnvironment.getLocalGraphicsEnvironment();
        final GraphicsDevice device = env.getDefaultScreenDevice();

        try {
            Field field = device.getClass().getDeclaredField("scale");

            if (field != null) {
                field.setAccessible(true);
                Object scale = field.get(device);

                if (scale instanceof Integer && ((Integer) scale).intValue() == 2) {
                    hasRetinaDisplayTrue = true;
                }
            }
        } catch (Exception ignore) {
        }
        //...
        return hasRetinaDisplayTrue;
    }

    /**
     * @return the annotationEnabled
     */
    public boolean isAnnotationEnabled() {
        return annotationEnabled;
    }

    /**
     * @param annotationEnabled the annotationEnabled to set
     */
    public void setAnnotationEnabled(boolean annotationEnabled) {
        this.annotationEnabled = annotationEnabled;
    }

    private class ZoomMouseAdaptor extends MouseAdapter {

        boolean dragging = false;

        @Override
        public void mouseClicked(MouseEvent evt) {
            final Point p = getPixelFromMouseEvent(evt);
            if (evt.getButton() == MouseEvent.BUTTON3) {
                if (wasMousePixelInsideChipBounds()) {
                    getRenderer().setXsel((short) p.x);
                    getRenderer().setYsel((short) p.y);
                } else {
                    getRenderer().setXsel((short) -1);
                    getRenderer().setYsel((short) -1);
                }
                log.info("Selected pixel x,y=" + getRenderer().getXsel() + "," + getRenderer().getYsel());
            } else {
                log.fine("clicked pixel " + getPixelFromMouseEventUnclipped(evt));
            }
        }

        @Override
        public void mousePressed(final MouseEvent evt) {
            dragging = false;
            if (is3DEnabled()) {
                final int btn = evt.getButton();
                if (btn == MouseEvent.BUTTON1 || btn == MouseEvent.BUTTON3) {
                    begin3dInteractionPreview();
                }
            }
            if (evt.getButton() == MouseEvent.BUTTON1 && !is3DEnabled() && !canvasFilterClaimsLeftDrag()) {
                // One-finger touchpad press-and-slide is a left-button drag.
                begin2dPan(evt.getPoint());
            } else if (evt.getButton() == MouseEvent.BUTTON3) {
                dragging = true;
                origin3dMouseDragStartPoint.setLocation(origin3dx, origin3dy);
                begin2dPan(evt.getPoint());
                log.fine(getMousePixel().toString());
            }
            log.fine("pressed pixel " + getPixelFromMouseEventUnclipped(evt));
        }

        @Override
        public void mouseReleased(final MouseEvent evt) {
            final boolean wasDragging = dragging;
            dragging = false;
            end3dInteractionPreview();
            if (is3DEnabled()) {
                log.fine("3d rotation: angley=" + angley + " deg anglex=" + anglex + " deg 3d origin: x="
                        + getOrigin3dx() + " y=" + getOrigin3dy());
            } else if (wasDragging) {
                if (!isZoomed()) {
                    // Unzoomed pan is reapplied from panPx on each computeBounds.
                    getZoom().panPx = new Vec(getZoom().panPx.add(getZoom().dragPx));
                    getClipArea().setDirty();
                }
                // While zoomed, pan was baked into the clip area during mouseDragged.
                getZoom().dragPx.clear();
                log.fine(String.format("pan=%s, zoom=%s", getZoom().panPx, zoom));
            }
            drStPx = null;
            mdStPt = null;
            log.fine("released pixel " + getPixelFromMouseEventUnclipped(evt));
            repaint();
        }

        @Override
        public void mouseDragged(final MouseEvent e) { // handle panning
            final int screenX = e.getX();
            final int screenY = e.getY();
            final int but1mask = InputEvent.BUTTON1_DOWN_MASK, but3mask = InputEvent.BUTTON3_DOWN_MASK;
            if (is3DEnabled()
                    && ((e.getModifiersEx() & but1mask) == but1mask || (e.getModifiersEx() & but3mask) == but3mask)) {
                begin3dInteractionPreview();
            }
            if ((e.getModifiersEx() & but1mask) == but1mask) {
                if (is3DEnabled()) {
                    final float maxAngle = 180f;
                    setAngley((maxAngle * (screenX - (glCanvas.getWidth() / 2))) / glCanvas.getWidth());
                    setAnglex((maxAngle * (screenY - (glCanvas.getHeight() / 2))) / glCanvas.getHeight());
                    log.fine(String.format("angleX=%6.1f deg, angleY=%6.1f", anglex, angley));
                    // Keep current 3D frustum; dirtying the 2D clip area changes apparent zoom.
                } else if (!canvasFilterClaimsLeftDrag()) {
                    pan2d(e);
                }
            } else if ((e.getModifiersEx() & but3mask) == but3mask) { // right mouse button drag
                if (is3DEnabled()) {
                    // mouse position x,y is in pixel coordinates in window glCanvas, but later on, the events will be
                    // drawn in
                    // chip coordinates (transformation applied). therefore here we set origin in pixel coordinates
                    // based on mouse
                    // position in window.
                    if (mdStPt == null) {
                        mdStPt = new Point(screenX, screenY);
                        origin3dMouseDragStartPoint.setLocation(origin3dx, origin3dy);
                    }
                    float dx = screenX - mdStPt.x;
                    float dy = screenY - mdStPt.y;
                    origin3dx = origin3dMouseDragStartPoint.x + Math.round((getChip().getMaxSize() * ((float) dx)) / glCanvas.getWidth());
                    origin3dy = origin3dMouseDragStartPoint.y + Math.round((getChip().getMaxSize() * ((float) -dy)) / glCanvas.getHeight());
                } else {
                    pan2d(e);
                }
            }
            repaint();
        }

        private void begin2dPan(Point p) {
            dragging = true;
            if (mdStPt == null) {
                mdStPt = new Point(p);
            } else {
                mdStPt.setLocation(p);
            }
            drStPx = new Vec(mdStPt.x / getScale(), -mdStPt.y / getScale());
            getZoom().dragPx.clear();
        }

        /** Pan in chip pixels. Drag-right moves the image with the pointer. */
        private void pan2d(final MouseEvent e) {
            Point mPt = e.getPoint();
            // drag in chip px is flipped vertically from screen drag
            Vec dr = new Vec(mPt.x / getScale(), -mPt.y / getScale());
            // mouseDragged can arrive without mousePressed (GLCanvas rebuilt on
            // chip switch / file close, or drag entered from outside the canvas).
            if (drStPx == null) {
                drStPx = new Vec(dr);
                getZoom().dragPx.clear();
                dragging = true;
            }
            Vec newDrag = dr.subtract(drStPx);
            if (isZoomed()) {
                // While zoomed, clip bounds are incremental; apply only the delta since last drag event.
                Vec delta = newDrag.subtract(getZoom().dragPx);
                getZoom().dragPx = newDrag;
                getClipArea().panFromCurrentBy(-delta.x, -delta.y);
                getClipArea().computeCenterPixel();
            } else {
                getZoom().dragPx = newDrag;
                getClipArea().setDirty();
            }
        }

    }

    /**
     * True when a selected filter owns left-drag (ROI, prober, labeler, …).
     * One-finger and left-button pans wait for that filter.
     */
    private boolean canvasFilterClaimsLeftDrag() {
        if (glCanvas == null) {
            return false;
        }
        for (MouseMotionListener listener : glCanvas.getMouseMotionListeners()) {
            if (listener instanceof CanvasLeftDragClaim claim && claim.claimsCanvasLeftDrag()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The camera view. A paint that arrives while Windows still has the window
     * hidden, which happens on wake from sleep, throws from JOGL instead of
     * drawing. That exception used to escape the event thread.
     */
    private static final class SleepSafeGLCanvas extends GLCanvas {
        private static final Logger GL_LOG = Logger.getLogger("net.sf.jaer");
        private long lastContextWarningMs;

        SleepSafeGLCanvas(GLCapabilities caps) {
            super(caps);
        }

        @Override
        public void paint(java.awt.Graphics g) {
            try {
                super.paint(g);
            } catch (GLException ex) {
                warnContext(ex);
            }
        }

        @Override
        public void display() {
            try {
                super.display();
            } catch (GLException ex) {
                warnContext(ex);
            }
        }

        private void warnContext(GLException ex) {
            long now = System.currentTimeMillis();
            if (now - lastContextWarningMs < 30_000L) {
                return;
            }
            lastContextWarningMs = now;
            String message = ex.getMessage() == null ? ex.toString() : ex.getMessage();
            int line = message.indexOf('\n');
            if (line > 0) {
                message = message.substring(0, line);
            }
            if (message.length() > 180) {
                message = message.substring(0, 180) + "...";
            }
            GL_LOG.warning("OpenGL view skipped a paint after sleep or while the window was hidden: " + message);
        }
    }
}
