/*
 * XYChart.java
 *
 * Semester project Matthias Schrag, HS07
 */
package net.sf.jaer.util.chart;


import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GL2ES1;
import com.jogamp.opengl.fixedfunc.GLMatrixFunc;
import java.awt.Color;
import java.awt.Font;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.logging.Level;
import java.util.logging.Logger;


import com.jogamp.opengl.util.awt.TextRenderer;

/**
 * The XYChart class.
 */
public class XYChart extends Chart {

	protected boolean gridEnabled = true;
	/** Bold horizontal line where the Y axis is 0, when 0 is inside the range. */
	private boolean zeroLineEnabled;
	/** Draw the Y axis title up the left side instead of across the top. */
	private boolean yAxisLabelVertical;
	/** Optional second Y axis, drawn on the right. Null leaves the plot unchanged. */
	private Axis rightAxis;
	private String rightAxisLabel = "";
	private float rightAxisR = 1f;
	private float rightAxisG = 1f;
	private float rightAxisB = 1f;
	private int rightTickWidth;

	/**
	 * Get the value of gridEnabled
	 *
	 * @return the value of gridEnabled
	 */
	public boolean isGridEnabled() {
		return gridEnabled;
	}

	/**
	 * Set the value of gridEnabled
	 *
	 * @param gridEnabled new value of gridEnabled
	 */
	public void setGridEnabled(boolean gridEnabled) {
		this.gridEnabled = gridEnabled;
	}

	/** Draw a bold grid line through Y = 0 when that value is on the axis. */
	public void setZeroLineEnabled(boolean zeroLineEnabled) {
		this.zeroLineEnabled = zeroLineEnabled;
	}

	/** Rotate the Y axis title so it reads upward along the left side. */
	public void setYAxisLabelVertical(boolean yAxisLabelVertical) {
		this.yAxisLabelVertical = yAxisLabelVertical;
	}

	/**
	 * A second vertical scale on the right. {@code label} is the full caption,
	 * including the unit. Pass null to remove it.
	 */
	public void setRightAxis(Axis axis, String label, float r, float g, float b) {
		this.rightAxis = axis;
		this.rightAxisLabel = label == null ? "" : label;
		this.rightAxisR = r;
		this.rightAxisG = g;
		this.rightAxisB = b;
		if (axis == null) {
			rightTickWidth = 0;
		}
		requestLayout();
	}

	public void clearRightAxis() {
		setRightAxis(null, "", 1f, 1f, 1f);
	}
	protected String[] axesLabels;
	protected TextRenderer axisLabelRenderer;
	protected TextRenderer textRenderer;
	private Rectangle[] axisLabelAreas;
	/** Extra pixels so a glyph's left side bearing is not clipped. */
	private int[] labelInkPad;
	/** Numeric ticks beside the grid lines. Off unless a caller asks. */
	private boolean tickLabelsEnabled;
	private final List<String> legendLabels = new ArrayList<>();
	private final List<float[]> legendColors = new ArrayList<>();
	/** Axis titles and tick numbers. Three times the previous 12 pt size. */
	private static final int AXIS_FONT_SIZE = 36;

	/** Draw the axis scale next to the grid. */
	public void setTickLabelsEnabled(boolean tickLabelsEnabled) {
		this.tickLabelsEnabled = tickLabelsEnabled;
	}

	/** One line in the legend, drawn in {@code rgb} above the plot. */
	public void addLegendEntry(String label, float r, float g, float b) {
		legendLabels.add(label);
		legendColors.add(new float[] {r, g, b});
	}

	/** Drop legend lines so a live plot can rewrite them. */
	public void clearLegend() {
		legendLabels.clear();
		legendColors.clear();
	}

	/**
	 * Create a new XYChart.
	 */
	public XYChart() {
		super();
	}

	/**
	 * Create a new XYChart with given title.
	 */
	public XYChart(String title) {
		super(title);
	}

	/**
	 * Create the components.
	 */
	@Override
	protected void createComponents(GL2 gl) {
		axisLabelRenderer = newLabelRenderer(new Font("SansSerif", Font.PLAIN, AXIS_FONT_SIZE));
		textRenderer = newLabelRenderer(new Font("SansSerif", Font.PLAIN, AXIS_FONT_SIZE));

		axesLabels = new String[2];
		axisLabelAreas = new Rectangle[axesLabels.length];
		labelInkPad = new int[axesLabels.length];
		for (int i = 0; i < axesLabels.length; i++) {
			StringBuilder buf = new StringBuilder();
			//            for(Category s : categories) {
			Category s = categories[0];
			buf.append(s.axes[i].title);
			if (s.axes[i].unit != null) {
				buf.append(" [" + s.axes[i].unit + "]");
			}
			buf.append('\n');
			//            }
			String str = buf.toString();
			axesLabels[i] = str.substring(0, str.length() - 1);
			Rectangle2D bounds = axisLabelRenderer.getBounds(axesLabels[i]);
			axisLabelAreas[i] = new Rectangle((int) bounds.getWidth(), (int) bounds.getHeight());
			labelInkPad[i] = Math.max(0, (int) Math.ceil(-bounds.getMinX()));
		}
	}

	@Override
	protected void drawBodyOverlay(GL2 gl) {
		if (!zeroLineEnabled || categories.length == 0) {
			return;
		}
		Axis yAxis = categories[0].axes[1];
		if (!(yAxis.size > 0.0)) {
			return;
		}
		double fraction = (0.0 - yAxis.min) / yAxis.size;
		if (fraction <= 0.0 || fraction >= 1.0) {
			return;
		}
		float[] fg = new float[4];
		getForeground().getColorComponents(fg);
		gl.glLineWidth(3f);
		gl.glColor3fv(fg, 0);
		gl.glBegin(GL.GL_LINES);
		gl.glVertex2d(0.0, fraction);
		gl.glVertex2d(1.0, fraction);
		gl.glEnd();
		gl.glLineWidth(1f);
	}

	/**
	 * Draw the decoration.
	 */
	@Override
	protected void drawDecoration(GL2 gl) {
		if (axisLabelRenderer == null || axesLabels == null || axisLabelAreas == null) {
			return;
		}
		releaseSeriesBuffer(gl);
		int width = surfaceWidth(gl, getWidth());
		int height = surfaceHeight(gl, getHeight());
		axisLabelRenderer.beginRendering(width, height);
		applyLabelColor(axisLabelRenderer);
		int xPad0 = labelInkPad == null ? 0 : labelInkPad[0];
		int xPad1 = labelInkPad == null ? 0 : labelInkPad[1];
		axisLabelRenderer.draw(axesLabels[0], axisLabelAreas[0].x + xPad0, axisLabelAreas[0].y);
		if (!yAxisLabelVertical) {
			axisLabelRenderer.draw(axesLabels[1], axisLabelAreas[1].x + xPad1, axisLabelAreas[1].y);
		}
		axisLabelRenderer.endRendering();
		if (yAxisLabelVertical && bodyArea != null) {
			drawVerticalYAxisLabel(gl, width, height);
		}
		if (rightAxis != null && !rightAxisLabel.isEmpty() && bodyArea != null) {
			drawVerticalRightAxisLabel(gl);
		}
		if (textRenderer != null && bodyArea != null && (tickLabelsEnabled || !legendLabels.isEmpty())) {
			textRenderer.beginRendering(width, height);
			if (tickLabelsEnabled && categories.length > 0) {
				applyLabelColor(textRenderer);
				drawTicks(textRenderer);
			}
			drawLegend(textRenderer);
			textRenderer.endRendering();
		}
	}

	/**
	 * Layout the components.
	 */
	@Override
	protected void layoutComponents(GL2 gl, int x, int y, int width, int height) {
		if (tickLabelsEnabled && axisLabelAreas != null) {
			layoutTickLabels(height);
			return;
		}
		Insets insets = getInsets();
		// layout x-axis labels
		axisLabelAreas[0].x = (bodyArea.x + bodyArea.width) - axisLabelAreas[0].width;
		axisLabelAreas[0].y = insets.bottom / 2;
		bodyArea.y += axisLabelAreas[0].height;
		bodyArea.height -= axisLabelAreas[0].height;
		// layout y-axis labels
		axisLabelAreas[1].x = insets.left / 2;
		axisLabelAreas[1].y = (bodyArea.y + bodyArea.height) - axisLabelAreas[1].height;
		bodyArea.x += axisLabelAreas[1].width;
		bodyArea.width -= axisLabelAreas[1].width;
	}

	/** Keep a left column for lag numbers and a bottom row for time numbers. */
	private void layoutTickLabels(int height) {
		int tickH = AXIS_FONT_SIZE;
		int tickW = AXIS_FONT_SIZE * 4;
		if (textRenderer != null && categories.length > 0) {
			Axis xAxis = categories[0].axes[0];
			Axis yAxis = categories[0].axes[1];
			float[] at = {0f, 0.25f, 0.5f, 0.75f, 1f};
			for (float f : at) {
				Rectangle2D xb = textRenderer.getBounds(formatTick(xAxis.min + f * xAxis.size));
				Rectangle2D yb = textRenderer.getBounds(formatTick(yAxis.min + f * yAxis.size));
				tickH = Math.max(tickH, (int) Math.ceil(Math.max(xb.getHeight(), yb.getHeight())));
				tickW = Math.max(tickW, (int) Math.ceil(yb.getWidth()));
			}
		}
		int bottomNeed = axisLabelAreas[0].height + tickH + 20;
		if (bodyArea.y < bottomNeed) {
			int grow = bottomNeed - bodyArea.y;
			bodyArea.y += grow;
			bodyArea.height -= grow;
		}
		int namePad = labelInkPad == null ? 0 : labelInkPad[1];
		int labelSpan = yAxisLabelVertical
				? axisLabelAreas[1].height + 12
				: axisLabelAreas[1].width + namePad + 16;
		int leftNeed = yAxisLabelVertical ? labelSpan + tickW + 20 : Math.max(tickW + 24, labelSpan);
		if (bodyArea.x < leftNeed) {
			int grow = leftNeed - bodyArea.x;
			bodyArea.x += grow;
			bodyArea.width -= grow;
		}
		int legendLines = Math.max(1, legendLabels.size());
		int legendH = legendLines * (tickH + 8) + tickH / 2 + 8;
		if (!legendLabels.isEmpty() && bodyArea.height > legendH + 40) {
			bodyArea.height -= legendH;
		}
		rightTickWidth = 0;
		if (rightAxis != null && textRenderer != null && bodyArea.width > 160) {
			int rightW = AXIS_FONT_SIZE * 3;
			float[] atRight = {0f, 0.25f, 0.5f, 0.75f, 1f};
			for (float f : atRight) {
				Rectangle2D rb = textRenderer.getBounds(formatTick(rightAxis.min + f * rightAxis.size));
				rightW = Math.max(rightW, (int) Math.ceil(rb.getWidth()));
			}
			int rightNeed = rightW + AXIS_FONT_SIZE + 28;
			if (bodyArea.width > rightNeed + 80) {
				bodyArea.width -= rightNeed;
				rightTickWidth = rightW;
			}
		}
		axisLabelAreas[0].x = bodyArea.x + Math.max(0, (bodyArea.width - axisLabelAreas[0].width) / 2);
		axisLabelAreas[0].y = 6;
		axisLabelAreas[1].x = 12;
		int aboveTicks = bodyArea.y + bodyArea.height + tickH / 2 + 8;
		int topLimit = height - axisLabelAreas[1].height - 2;
		axisLabelAreas[1].y = Math.min(aboveTicks, Math.max(2, topLimit));
		if (yAxisLabelVertical) {
			axisLabelAreas[1].x = bodyArea.x - tickW - 18;
		}
	}

	/**
	 * Y title reading upward. Positive screen Y is the positive end of the axis.
	 * The baseline sits just left of the tick numbers.
	 */
	private void drawVerticalYAxisLabel(GL2 gl, int width, int height) {
		String label = axesLabels[1];
		float textW = Math.max(1f, axisLabelAreas[1].width);
		float avail = Math.max(40f, bodyArea.height - 8f);
		float scale = textW > avail ? avail / textW : 1f;
		float drawn = textW * scale;
		float x = axisLabelAreas[1].x;
		float y = bodyArea.y + (bodyArea.height - drawn) / 2f;
		gl.glDisable(GL2ES1.GL_CLIP_PLANE0);
		gl.glDisable(GL2ES1.GL_CLIP_PLANE1);
		gl.glDisable(GL2ES1.GL_CLIP_PLANE2);
		gl.glDisable(GL2ES1.GL_CLIP_PLANE3);
		gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
		gl.glPushMatrix();
		gl.glLoadIdentity();
		gl.glTranslatef(x, y, 0f);
		gl.glRotatef(90f, 0f, 0f, 1f);
		axisLabelRenderer.begin3DRendering();
		applyLabelColor(axisLabelRenderer);
		axisLabelRenderer.draw3D(label, 0f, 0f, 0f, scale);
		axisLabelRenderer.end3DRendering();
		gl.glPopMatrix();
	}

	/** Temperature caption reading upward, to the right of its tick numbers. */
	private void drawVerticalRightAxisLabel(GL2 gl) {
		String label = rightAxisLabel;
		Rectangle2D bounds = axisLabelRenderer.getBounds(label);
		float textW = Math.max(1f, (float) bounds.getWidth());
		float avail = Math.max(40f, bodyArea.height - 8f);
		float scale = textW > avail ? avail / textW : 1f;
		float drawn = textW * scale;
		float x = bodyArea.x + bodyArea.width + rightTickWidth + 16 + AXIS_FONT_SIZE;
		float y = bodyArea.y + (bodyArea.height - drawn) / 2f;
		gl.glDisable(GL2ES1.GL_CLIP_PLANE0);
		gl.glDisable(GL2ES1.GL_CLIP_PLANE1);
		gl.glDisable(GL2ES1.GL_CLIP_PLANE2);
		gl.glDisable(GL2ES1.GL_CLIP_PLANE3);
		gl.glMatrixMode(GLMatrixFunc.GL_MODELVIEW);
		gl.glPushMatrix();
		gl.glLoadIdentity();
		gl.glTranslatef(x, y, 0f);
		gl.glRotatef(90f, 0f, 0f, 1f);
		axisLabelRenderer.begin3DRendering();
		axisLabelRenderer.setColor(rightAxisR, rightAxisG, rightAxisB, 1f);
		axisLabelRenderer.draw3D(label, 0f, 0f, 0f, scale);
		axisLabelRenderer.end3DRendering();
		gl.glPopMatrix();
	}

	/** Colored dashes and captions in the band above the plot. */
	private void drawLegend(TextRenderer renderer) {
		if (legendLabels.isEmpty() || bodyArea == null) {
			return;
		}
		int lineH = (int) Math.ceil(renderer.getBounds("Ag").getHeight()) + 6;
		int swatchW = (int) Math.ceil(renderer.getBounds("— ").getWidth());
		int y = bodyArea.y + bodyArea.height + lineH / 2 + 4;
		int x0 = bodyArea.x;
		for (int i = legendLabels.size() - 1; i >= 0; i--) {
			float[] color = legendColors.get(i);
			renderer.setColor(color[0], color[1], color[2], 1f);
			renderer.draw("—", x0, y);
			renderer.setColor(1f, 1f, 1f, 1f);
			renderer.draw(legendLabels.get(i), x0 + swatchW, y);
			y += lineH;
		}
	}

	/** Scale numbers on the grid lines. X is time, Y is the other axis. */
	private void drawTicks(TextRenderer renderer) {
		Axis xAxis = categories[0].axes[0];
		Axis yAxis = categories[0].axes[1];
		float[] at = {0f, 0.25f, 0.5f, 0.75f, 1f};
		for (float f : at) {
			String xs = formatTick(xAxis.min + f * xAxis.size);
			Rectangle2D xb = renderer.getBounds(xs);
			int tx = bodyArea.x + Math.round(f * bodyArea.width) - (int) (xb.getWidth() / 2.0);
			if (f <= 0.001f) {
				tx = bodyArea.x;
			} else if (f >= 0.999f) {
				tx = bodyArea.x + bodyArea.width - (int) xb.getWidth();
			}
			int ty = bodyArea.y - (int) xb.getHeight() - 4;
			renderer.draw(xs, Math.max(2, tx), Math.max(2, ty));

			String ys = formatTick(yAxis.min + f * yAxis.size);
			Rectangle2D yb = renderer.getBounds(ys);
			int yx = bodyArea.x - (int) yb.getWidth() - 8;
			int yy = bodyArea.y + Math.round(f * bodyArea.height) - (int) (yb.getHeight() / 2.0);
			renderer.draw(ys, Math.max(2, yx), Math.max(2, yy));
		}
		if (rightAxis != null && rightTickWidth > 0) {
			renderer.setColor(rightAxisR, rightAxisG, rightAxisB, 1f);
			for (float f : at) {
				String rs = formatTick(rightAxis.min + f * rightAxis.size);
				Rectangle2D rb = renderer.getBounds(rs);
				int rx = bodyArea.x + bodyArea.width + 8;
				int ry = bodyArea.y + Math.round(f * bodyArea.height) - (int) (rb.getHeight() / 2.0);
				renderer.draw(rs, rx, Math.max(2, ry));
			}
			applyLabelColor(renderer);
		}
	}

	static String formatTick(double value) {
		double magnitude = Math.abs(value);
		if (magnitude < 0.005) {
			return "0";
		}
		if (magnitude >= 100.0) {
			return String.format(Locale.US, "%.0f", value);
		}
		if (magnitude >= 10.0) {
			return String.format(Locale.US, "%.1f", value);
		}
		return String.format(Locale.US, "%.2f", value);
	}

	/**
	 * Draw the background of the chart. The grid could be drawn by this method.
	 * An OpenGL list is created for this.
	 */
	@Override
	protected void drawStaticBackground(GL2 gl) {
		float[] fg = new float[4];
		getForeground().getColorComponents(fg);
		gl.glColor3fv(fg, 0);
		gl.glBegin(GL.GL_LINE_LOOP);
		gl.glVertex2f(0.0f, 0.0f);
		gl.glVertex2f(1.0f, 0.0f);
		gl.glVertex2f(1.0f, 1.0f);
		gl.glVertex2f(0.0f, 1.0f);
		gl.glEnd();

		if (isGridEnabled()) {
			gl.glBegin(GL.GL_LINES);
			gl.glVertex2f(0.0f, 0.25f);
			gl.glVertex2f(1.0f, 0.25f);
			gl.glVertex2f(0.0f, 0.5f);
			gl.glVertex2f(1.0f, 0.5f);
			gl.glVertex2f(0.0f, 0.75f);
			gl.glVertex2f(1.0f, 0.75f);
			gl.glColor3f(0.5f, 0.5f, 0.5f);
			gl.glVertex2f(0.0f, 0.125f);
			gl.glVertex2f(1.0f, 0.125f);
			gl.glVertex2f(0.0f, 0.375f);
			gl.glVertex2f(1.0f, 0.375f);
			gl.glVertex2f(0.0f, 0.625f);
			gl.glVertex2f(1.0f, 0.625f);
			gl.glVertex2f(0.0f, 0.875f);
			gl.glVertex2f(1.0f, 0.875f);
			gl.glEnd();
		}
	}

	private static void delay(long ms) {
		try {
			Thread.sleep(ms);
		} catch (InterruptedException ex) {
			Logger.getLogger(XYChart.class.getName()).log(Level.SEVERE, null, ex);
		}
	}

	/**
	 * A test method.
	 */
	 public static void main(String[] args) {
		 Random r = new Random();
		 XYChart chart = new XYChart("Status");
		 //        chart.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
		 chart.setInsets(new Insets(10, 10, 10, 10)); // top left bottom right
		 chart.setBackground(Color.YELLOW);
		 int NPOINTS = 100;
		 Series series = new Series(2);
		 series.add(0.0f, 0.0f);
		 series.add(0.5f, 1.0f);
		 series.add(0.8f, 0.8f);
		 series.add(1.0f, 0.0f);
		 Axis timeAxis = new Axis();
		 timeAxis.setTitle("dt");
		 timeAxis.setUnit("ms");
		 timeAxis.setRange(0.0, 1.0);
		 Axis ratio = new Axis(0, 1);
		 ratio.setTitle("ratio");
		 ratio.setUnit("%");
		 Axis[] axes = new Axis[]{timeAxis, ratio};
		 Category category = new Category(series, axes);
		 category.setColor(new float[]{1.0f, 0.0f, 0.0f});
		 //        series.setLineWidth(4);
		 chart.addCategory(category);
		 javax.swing.JFrame frame = new javax.swing.JFrame();
		 frame.setSize(800, 600);
		 frame.getContentPane().add(chart);
		 frame.setDefaultCloseOperation(javax.swing.JFrame.EXIT_ON_CLOSE);
		 frame.setVisible(true);
		 chart.repaint();
		 System.out.println("first paint");
		 delay(500);
		 timeAxis.setMaximum(10);
		 System.out.println("rescale y axis");
		 chart.repaint();
		 delay(500);
		 timeAxis.setMinimum(-3);
		 ratio.setMaximum(2);
		 series.clear();
		 chart.repaint();
		 System.out.println("cleared points");
		 delay(1000);
		 series.add(0.0f, r.nextFloat());
		 series.add(0.5f, r.nextFloat());
		 series.add(0.8f, r.nextFloat());
		 series.add(1.0f, r.nextFloat());
		 chart.repaint();
		 System.out.println("new x,y axes, new points");
		 delay(1000);
		 series.clear();
		 chart.repaint();
		 System.out.println("cleared points, starting strip chart");
		 float t = 0;
		 while (true) {
			 float y = r.nextFloat() + .5f;
			 float x = t;
			 t = t + 1;
			 series.add(x, y);
			 delay(30);
			 timeAxis.setMaximum(t);
			 timeAxis.setMinimum(t - NPOINTS);
			 timeAxis.setUnit(String.format("%f", t));
			 chart.repaint();
		 }

	 }
}
