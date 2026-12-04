package net.sf.jaer.util;

import java.awt.Font;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.UIDefaults;
import javax.swing.UIManager;
import javax.swing.plaf.FontUIResource;

/**
 * Picks a Swing UI scale on Linux before AWT reads it.
 * <p>
 * JDK 17 and later take the X11 scale only from the {@code GDK_SCALE}
 * environment variable ({@code sun.awt.X11GraphicsDevice} /
 * {@code systemScale.c}). GNOME no longer exports {@code GDK_SCALE}, so a
 * 200% Ubuntu session still gets Java scale 1. Menus and dialogs stay at the
 * Metal 12px font on a ~3800×2000 panel.
 * <p>
 * {@code sun.java2d.uiScale} is latched when {@code SunGraphicsEnvironment}
 * initializes, and X11 then truncates it to an integer. Call
 * {@link #applyIfUnset()} after launcher {@code -D} flags and before the first
 * {@code Toolkit} use. An explicit {@code -Dsun.java2d.uiScale} or
 * {@code GDK_SCALE} is left unchanged. Override with
 * {@code -Dsun.java2d.uiScale=1}.
 */
public final class LinuxUiScale {

    static final String UI_SCALE_PROPERTY = "sun.java2d.uiScale";
    /** Desktop factors below this stay at Java scale 1. 1.5 becomes 2 because X11 truncates. */
    static final double APPLY_AT = 1.5;
    static final int MAX_SCALE = 4;

    private static final Pattern NUMBER = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern MONITOR_SCALE = Pattern.compile(
            "<scale>\\s*([0-9]+(?:\\.[0-9]+)?)\\s*</scale>");
    private static final Pattern XFT_DPI = Pattern.compile("(?m)^Xft\\.dpi:\\s*([0-9]+(?:\\.[0-9]+)?)");
    private static final Pattern KDE_SCALE = Pattern.compile("(?m)^ScaleFactor=([0-9]+(?:\\.[0-9]+)?)");

    private static volatile String description;
    private static volatile int requestedScale;

    private LinuxUiScale() {
    }

    /**
     * Sets {@code sun.java2d.uiScale} when this is Linux and neither that
     * property nor {@code GDK_SCALE} is already set. Safe to call more than once.
     */
    public static void applyIfUnset() {
        if (description != null || !isLinux()) {
            return;
        }
        try {
            String existing = System.getProperty(UI_SCALE_PROPERTY);
            if (existing != null && !existing.isBlank()) {
                description = "Linux UI scale left at -D" + UI_SCALE_PROPERTY + "=" + existing;
                return;
            }
            String gdk = System.getenv("GDK_SCALE");
            if (gdk != null && !gdk.isBlank()) {
                description = "Linux UI scale left to GDK_SCALE=" + gdk.trim();
                return;
            }
            ScaleReading reading = detect(new SystemProbe());
            int ui = toJavaUiScale(reading.factor);
            if (ui <= 1) {
                description = "Linux UI scale left at 1 (" + reading.source + ")";
                return;
            }
            System.setProperty(UI_SCALE_PROPERTY, Integer.toString(ui));
            requestedScale = ui;
            description = "Linux UI scale " + ui + " from " + reading.source
                    + " (desktop factor " + trim(reading.factor) + ")";
        } catch (RuntimeException e) {
            description = "Linux UI scale detection failed: " + e;
        }
    }

    /**
     * Logs the decision. If the Java2D transform ignored {@code sun.java2d.uiScale}
     * because AWT was already up, scales Swing fonts so menus stay readable.
     */
    public static void logResult(Logger log) {
        if (description == null || log == null) {
            return;
        }
        if (requestedScale <= 1) {
            log.info(description);
            return;
        }
        double actual = -1;
        try {
            actual = currentTransformScale();
        } catch (RuntimeException e) {
            log.info(description + " (could not read Java2D scale: " + e + ")");
            return;
        }
        if (actual + 0.05 >= requestedScale) {
            log.info(description);
            return;
        }
        log.warning(description + "; Java2D transform is " + trim(actual)
                + ". Scaling Swing fonts because sun.java2d.uiScale was read too late.");
        scaleSwingFonts(requestedScale);
    }

    static boolean isLinux() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(Locale.ROOT).contains("linux");
    }

    /** X11 keeps only the integer part of {@code sun.java2d.uiScale}. Round 1.5 up to 2. */
    static int toJavaUiScale(double factor) {
        if (!(factor >= APPLY_AT) || factor > MAX_SCALE + 0.5) {
            return 1;
        }
        int rounded = (int) Math.round(factor);
        if (rounded < 2) {
            rounded = 2;
        }
        if (rounded > MAX_SCALE) {
            rounded = MAX_SCALE;
        }
        return rounded;
    }

    static ScaleReading detect(Probe probe) {
        double text = positiveOr(parseNumber(probe.gsettings(
                "org.gnome.desktop.interface", "text-scaling-factor")), 1.0);

        Double gnome = parseNumber(probe.gsettings(
                "org.gnome.desktop.interface", "scaling-factor"));
        if (gnome != null && gnome >= APPLY_AT) {
            return new ScaleReading(gnome, "gsettings scaling-factor");
        }

        Double monitors = maxMonitorScale(probe.homeFile(".config/monitors.xml"));
        if (monitors != null && monitors >= APPLY_AT) {
            return new ScaleReading(monitors, "~/.config/monitors.xml");
        }
        if (monitors != null) {
            if (text >= APPLY_AT) {
                return new ScaleReading(text, "gsettings text-scaling-factor");
            }
            return new ScaleReading(1, "monitors.xml scale " + trim(monitors));
        }

        double xft = xftDpiScale(probe.xrdbQuery());
        if (xft >= APPLY_AT) {
            return new ScaleReading(xft, "Xft.dpi");
        }

        Double kde = kdeScaleFactor(probe.homeFile(".config/kdeglobals"));
        if (kde != null && kde >= APPLY_AT) {
            return new ScaleReading(kde, "~/.config/kdeglobals");
        }

        if (text >= APPLY_AT) {
            return new ScaleReading(text, "gsettings text-scaling-factor");
        }
        return new ScaleReading(1, "no desktop scale at or above " + trim(APPLY_AT));
    }

    static Double parseNumber(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        Matcher m = NUMBER.matcher(text);
        Double last = null;
        while (m.find()) {
            last = Double.valueOf(m.group(1));
        }
        return last;
    }

    /** @return the largest {@code <scale>} or null when the file has none */
    static Double maxMonitorScale(String xml) {
        if (xml == null || xml.isBlank()) {
            return null;
        }
        Matcher m = MONITOR_SCALE.matcher(xml);
        Double max = null;
        while (m.find()) {
            double v = Double.parseDouble(m.group(1));
            if (max == null || v > max) {
                max = v;
            }
        }
        return max;
    }

    /** {@code Xft.dpi / 96}, or 0 when the query has no Xft.dpi line. */
    static double xftDpiScale(String xrdb) {
        if (xrdb == null || xrdb.isBlank()) {
            return 0;
        }
        Matcher m = XFT_DPI.matcher(xrdb);
        if (!m.find()) {
            return 0;
        }
        double dpi = Double.parseDouble(m.group(1));
        if (dpi < 50 || dpi > 96 * (MAX_SCALE + 1)) {
            return 0;
        }
        return dpi / 96.0;
    }

    static Double kdeScaleFactor(String kdeglobals) {
        if (kdeglobals == null || kdeglobals.isBlank()) {
            return null;
        }
        Matcher m = KDE_SCALE.matcher(kdeglobals);
        if (!m.find()) {
            return null;
        }
        return Double.valueOf(m.group(1));
    }

    private static void scaleSwingFonts(float factor) {
        UIDefaults defs = UIManager.getLookAndFeelDefaults();
        List<Object> keys = new ArrayList<>();
        Enumeration<Object> e = defs.keys();
        while (e.hasMoreElements()) {
            keys.add(e.nextElement());
        }
        for (Object key : keys) {
            Object value = defs.get(key);
            if (value instanceof Font) {
                Font font = (Font) value;
                defs.put(key, new FontUIResource(font.deriveFont(font.getSize2D() * factor)));
            }
        }
    }

    private static double currentTransformScale() {
        GraphicsConfiguration gc = GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getDefaultScreenDevice().getDefaultConfiguration();
        return gc.getDefaultTransform().getScaleX();
    }

    private static double positiveOr(Double value, double fallback) {
        if (value == null || !(value > 0)) {
            return fallback;
        }
        return value;
    }

    private static String trim(double v) {
        if (v == Math.rint(v)) {
            return Long.toString(Math.round(v));
        }
        return Double.toString(v);
    }

    interface Probe {
        String gsettings(String schema, String key);

        String homeFile(String relativePath);

        String xrdbQuery();
    }

    static final class ScaleReading {
        final double factor;
        final String source;

        ScaleReading(double factor, String source) {
            this.factor = factor;
            this.source = source;
        }
    }

    private static final class SystemProbe implements Probe {
        @Override
        public String gsettings(String schema, String key) {
            return run("gsettings", "get", schema, key);
        }

        @Override
        public String homeFile(String relativePath) {
            String home = System.getProperty("user.home");
            if (home == null || home.isBlank()) {
                return null;
            }
            Path path = Path.of(home, relativePath.split("/"));
            try {
                if (!Files.isRegularFile(path)) {
                    return null;
                }
                return Files.readString(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
                return null;
            }
        }

        @Override
        public String xrdbQuery() {
            return run("xrdb", "-query");
        }

        private static String run(String... cmd) {
            Process process = null;
            try {
                process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                Thread drain = drain(process.getInputStream(), buf);
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                    return null;
                }
                drain.join(500);
                if (process.exitValue() != 0) {
                    return null;
                }
                return buf.toString(StandardCharsets.UTF_8);
            } catch (IOException | InterruptedException e) {
                if (process != null) {
                    process.destroyForcibly();
                }
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                return null;
            }
        }

        private static Thread drain(InputStream in, ByteArrayOutputStream buf) {
            Thread t = new Thread(() -> {
                try {
                    in.transferTo(buf);
                } catch (IOException ignored) {
                }
            }, "linux-ui-scale");
            t.setDaemon(true);
            t.start();
            return t;
        }
    }
}
