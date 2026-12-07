/*
 * Chart.java
 *
 * A Chart is an abstraction all chart classes in the package.
 * It displays data series in categories onto a OpenGL device.
 *
 * Semester project Matthias Schrag, HS07
 */
package net.sf.jaer.util.chart;


import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GL2ES1;
import com.jogamp.opengl.GLAutoDrawable;
import com.jogamp.opengl.GLEventListener;
import com.jogamp.opengl.GLException;
import com.jogamp.opengl.awt.GLJPanel;
import com.jogamp.opengl.fixedfunc.GLMatrixFunc;
import com.jogamp.opengl.glu.GLU;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.util.Arrays;
import java.util.logging.Logger;


import com.jogamp.opengl.util.awt.TextRenderer;

/**
 * The Chart class.
 * A Chart is an abstraction all chart classes in the package.
 * It displays data series in categories onto a OpenGL device.
 */
public abstract class Chart extends GLJPanel {

	//    static Logger log=Logger.getLogger("net.sf.jaer");
	/** The title of the chart. */
	protected String title = "";
	/** The chart's categories. */
	protected Category[] categories = new Category[0];
	/** Indicator whether the chart is running. */
	protected boolean running;
	/** A GL util object. */
	protected GLU glu;
	/** The insets, top left bottom right. */
	protected Insets insets = new Insets(10, 10, 10, 10);
	/** Title size in points. The lag plot sets this to match its axis labels. */
	private int titleFontSize = 16;

	/** Point size of the chart title. Takes effect the next time the chart is shown. */
	public void setTitleFontSize(int titleFontSize) {
		this.titleFontSize = Math.max(8, titleFontSize);
	}
	/** The area to draw the chart body. */
	protected Rectangle bodyArea;
	/** Set when an axis change should rebuild the body before the next paint. */
	protected boolean layoutDirty;

	/** Rebuild the plot margins on the next paint. */
	protected void requestLayout() {
		layoutDirty = true;
	}
	private long lastContextWarningMs;

	/**
	 * A paint while the window is hidden, including the first paint after sleep,
	 * throws from JOGL. Skip that paint. The next visible paint draws again.
	 */
	@Override
	public void paintComponent(Graphics g) {
		try {
			super.paintComponent(g);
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
		Logger.getLogger("net.sf.jaer").warning(
				"Chart skipped a paint after sleep or while the window was hidden: " + message);
	}

	/**
	 * Create a new chart.
	 */
	public Chart() {
		glu = new GLU();
		addGLEventListener(new Renderer());   // let chart draw itself
		setDoubleBuffered(true);
	}

	/**
	 * Create a new chart with given title.
	 */
	public Chart(String title) {
		this.title = title;
		glu = new GLU();
		addGLEventListener(new Renderer());   // let chart draw itself
	}

	/**
	 * Get the title.
	 */
	public String getTitle() {
		return title;
	}

	/**
	 * Set the title.
	 */
	public void setTitle(String title) {
		this.title = title;
	}

	/**
	 * Add a category to the chart.
	 * The series is aliased.
	 */
	public void addCategory(Category category) {
		//        assert !running;
		int count = categories.length;
		Category[] cats = Arrays.copyOf(categories, count + 1);
		cats[count] = category;
		categories = cats;
	}

	public void clear() {
		categories = new Category[0];
	}

	/**
	 * Get the insets.
	 */
	@Override
	public Insets getInsets() {
		return insets;
	}

	/**
	 * Set the insets.
	 */
	public void setInsets(Insets insets) {
		this.insets = insets;
	}

	/**
	 * Draw the background of the chart. The grid could be drawn by this method.
	 * An OpenGL list is created for this.
	 */
	protected void drawStaticBackground(GL2 gl) {
	}

	/**
	 * Create the components.
	 */
	protected abstract void createComponents(GL2 gl);

	/**
	 * Layout the components.
	 */
	protected abstract void layoutComponents(GL2 gl, int x, int y, int width, int height);

	/**
	 * Draw the decoration.
	 */
	protected abstract void drawDecoration(GL2 gl);

	/**
	 * Extra lines in the chart body, in the same 0–1 coordinates as the grid.
	 * Called every frame, after the grid and before the series.
	 */
	protected void drawBodyOverlay(GL2 gl) {
	}

	/**
	 * Glyph quads, not vertex arrays. A series leaves an array buffer bound, and
	 * {@code glDrawArrays(GL_QUADS)} then paints the labels off-screen.
	 */
	protected static TextRenderer newLabelRenderer(Font font) {
		TextRenderer renderer = new TextRenderer(font, true, true);
		renderer.setUseVertexArrays(false);
		return renderer;
	}

	/** Drop a series vertex buffer so the next glyph quad is not read from it. */
	protected static void releaseSeriesBuffer(GL2 gl) {
		gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
	}

	/** Foreground, or white-on-dark / black-on-light when the two colors are too close. */
	protected void applyLabelColor(TextRenderer renderer) {
		float[] fg = new float[4];
		float[] bg = new float[4];
		getForeground().getRGBComponents(fg);
		getBackground().getRGBComponents(bg);
		float contrast = Math.abs(fg[0] - bg[0]) + Math.abs(fg[1] - bg[1]) + Math.abs(fg[2] - bg[2]);
		if (contrast < 0.45f) {
			if (bg[0] + bg[1] + bg[2] < 1.5f) {
				renderer.setColor(1f, 1f, 1f, 1f);
			} else {
				renderer.setColor(0f, 0f, 0f, 1f);
			}
			return;
		}
		renderer.setColor(fg[0], fg[1], fg[2], fg[3] == 0f ? 1f : fg[3]);
	}

	protected static int surfaceWidth(GL2 gl, int fallback) {
		int[] vp = new int[4];
		gl.glGetIntegerv(GL.GL_VIEWPORT, vp, 0);
		return vp[2] > 0 ? vp[2] : fallback;
	}

	protected static int surfaceHeight(GL2 gl, int fallback) {
		int[] vp = new int[4];
		gl.glGetIntegerv(GL.GL_VIEWPORT, vp, 0);
		return vp[3] > 0 ? vp[3] : fallback;
	}

	/**
	 * The OpenGL Renderer class for chart objects.
	 */
	public class Renderer implements GLEventListener {

		/** The area to draw the title. */
		private Rectangle titleArea;
		/** A renderer for the title. */
		private TextRenderer titleRenderer;
		protected int gridId; // the opengl id to access drawing list to draw grid

		/**
		 * Initialize the view for OpenGL drawing.
		 */
		@Override
		public void init(GLAutoDrawable drawable) {
			running = true;
			GL2 gl = drawable.getGL().getGL2();

			// background color. getColorComponents leaves alpha at 0, and a GLJPanel
			// then composites the labels away.
			float[] bg = new float[4];
			getBackground().getRGBComponents(bg);
			if (bg[3] == 0f) {
				bg[3] = 1f;
			}
			gl.glClearColor(bg[0], bg[1], bg[2], bg[3]);

			// title
			titleRenderer = newLabelRenderer(new Font("SansSerif", Font.PLAIN, titleFontSize));
			Rectangle2D bounds = titleRenderer.getBounds(title);
			titleArea = new Rectangle((int) bounds.getWidth(), (int) bounds.getHeight());

			/* create grid drawing routine */
			gridId = gl.glGenLists(1);
			gl.glNewList(gridId, GL2.GL_COMPILE);
			drawStaticBackground(gl);
			gl.glEndList();

			createComponents(drawable.getGL().getGL2());
		}

		@Override
		public void reshape(GLAutoDrawable drawable, int x, int y, int width, int height) {
			GL2 gl = drawable.getGL().getGL2();
			gl.glMatrixMode(GLMatrixFunc.GL_PROJECTION);
			gl.glLoadIdentity();
			glu.gluOrtho2D(0, width, 0, height); // left, right, bottom, top
			/* layout components */
			Insets insets = getInsets();
			bodyArea = new Rectangle(insets.left, insets.bottom, width - insets.left - insets.right, height - insets.bottom - insets.top);
			// layout title
			titleArea.x = Math.max(4, (width - titleArea.width) / 2);
			titleArea.y = height - (insets.top / 2) - titleArea.height;
			bodyArea.height -= titleArea.height;

			layoutComponents(gl, x, y, width, height);

			/* set cliping area for body: left, right, bottom, top. */
			gl.glClipPlane(GL2ES1.GL_CLIP_PLANE0, new double[]{1.0, 0.0, 0.0, -bodyArea.x}, 0);
			gl.glClipPlane(GL2ES1.GL_CLIP_PLANE1, new double[]{-1.0, 0.0, 0.0, bodyArea.x + bodyArea.width}, 0);
			gl.glClipPlane(GL2ES1.GL_CLIP_PLANE2, new double[]{0.0, 1.0, 0.0, -bodyArea.y}, 0);
			gl.glClipPlane(GL2ES1.GL_CLIP_PLANE3, new double[]{0.0, -1.0, 0.0, bodyArea.x + bodyArea.height}, 0);
		}

		/**
		 * Draw the chart view onto OpenGL drawable.
		 * The chart is drawn in the rectangular area [0, 0, width-1, height-1].
		 */
		@Override
		public void display(GLAutoDrawable drawable) {
			drawable.getContext().makeCurrent();
			GL2 gl = drawable.getGL().getGL2();
			gl.glClear(GL.GL_COLOR_BUFFER_BIT);
			gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
			gl.glLoadIdentity();

			if (layoutDirty) {
				layoutDirty = false;
				int layoutW = surfaceWidth(gl, getWidth());
				int layoutH = surfaceHeight(gl, getHeight());
				Insets layoutInsets = getInsets();
				bodyArea = new Rectangle(layoutInsets.left, layoutInsets.bottom,
						Math.max(1, layoutW - layoutInsets.left - layoutInsets.right),
						Math.max(1, layoutH - layoutInsets.bottom - layoutInsets.top));
				if (titleArea != null) {
					bodyArea.height -= titleArea.height;
				}
				layoutComponents(gl, 0, 0, layoutW, layoutH);
				gl.glClipPlane(GL2ES1.GL_CLIP_PLANE0, new double[]{1.0, 0.0, 0.0, -bodyArea.x}, 0);
				gl.glClipPlane(GL2ES1.GL_CLIP_PLANE1, new double[]{-1.0, 0.0, 0.0, bodyArea.x + bodyArea.width}, 0);
				gl.glClipPlane(GL2ES1.GL_CLIP_PLANE2, new double[]{0.0, 1.0, 0.0, -bodyArea.y}, 0);
				gl.glClipPlane(GL2ES1.GL_CLIP_PLANE3, new double[]{0.0, -1.0, 0.0, bodyArea.x + bodyArea.height}, 0);
			}

			/* draw body first so a series buffer cannot steal the label quads */
			if (bodyArea != null) {
				gl.glPushMatrix();
				gl.glTranslated(bodyArea.x, bodyArea.y, 0);
				gl.glScaled(bodyArea.width, bodyArea.height, 1);
				gl.glCallList(gridId);
				drawBodyOverlay(gl);
				for (Category category : categories) {
					category.draw(gl);
				}
				gl.glPopMatrix();
			}

			releaseSeriesBuffer(gl);
			int width = surfaceWidth(gl, getWidth());
			int height = surfaceHeight(gl, getHeight());
			if (titleRenderer != null && title != null && !title.isEmpty() && titleArea != null) {
				int titleWidth = (int) Math.ceil(titleRenderer.getBounds(title).getWidth());
				titleArea.x = Math.max(4, (width - titleWidth) / 2);
				titleRenderer.beginRendering(width, height);
				applyLabelColor(titleRenderer);
				titleRenderer.draw(title, titleArea.x, titleArea.y);
				titleRenderer.endRendering();
			}
			drawDecoration(gl);
		}

		/**
		 * Do nothing on changed display.
		 */
		public void displayChanged(GLAutoDrawable drawable, boolean modeChanged, boolean deviceChanged) {
		}

		@Override
		public void dispose(GLAutoDrawable arg0) {
			// TODO Auto-generated method stub

		}
	}
}
