package net.sf.jaer.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import net.sf.jaer.util.LinuxUiScale.Probe;
import net.sf.jaer.util.LinuxUiScale.ScaleReading;

public class LinuxUiScaleTest {

    @Test
    public void roundsFractionalDesktopScaleUpToIntegerJavaScale() {
        assertEquals(1, LinuxUiScale.toJavaUiScale(1.0));
        assertEquals(1, LinuxUiScale.toJavaUiScale(1.49));
        assertEquals(2, LinuxUiScale.toJavaUiScale(1.5));
        assertEquals(2, LinuxUiScale.toJavaUiScale(2.0));
        assertEquals(2, LinuxUiScale.toJavaUiScale(2.4));
        assertEquals(3, LinuxUiScale.toJavaUiScale(2.6));
        assertEquals(1, LinuxUiScale.toJavaUiScale(100));
    }

    @Test
    public void ubuntuMonitorsXmlScaleTwoBeatsUnsetGnomeFactor() {
        ScaleReading reading = LinuxUiScale.detect(probe(
                "uint32 0",
                "1.0",
                "<monitors><configuration><scale>1</scale></configuration>"
                        + "<configuration><scale>2</scale></configuration></monitors>",
                null,
                "Xft.dpi:\t96\n"));
        assertEquals(2.0, reading.factor, 0.001);
        assertTrue(reading.source.contains("monitors.xml"));
    }

    @Test
    public void explicitHundredPercentDoesNotUseStaleXftDpi() {
        ScaleReading reading = LinuxUiScale.detect(probe(
                "uint32 0",
                "1.0",
                "<scale>1</scale>",
                null,
                "Xft.dpi:\t192\n"));
        assertEquals(1.0, reading.factor, 0.001);
        assertTrue(reading.source.contains("monitors.xml"));
    }

    @Test
    public void textScalingAppliesWhenWindowsStayAtOne() {
        ScaleReading reading = LinuxUiScale.detect(probe(
                "uint32 0",
                "1.5",
                "<scale>1</scale>",
                null,
                null));
        assertEquals(1.5, reading.factor, 0.001);
        assertTrue(reading.source.contains("text-scaling-factor"));
    }

    @Test
    public void xftDpiUsedWhenMonitorsFileIsMissing() {
        ScaleReading reading = LinuxUiScale.detect(probe(
                null,
                null,
                null,
                null,
                "Xft.antialias:\t1\nXft.dpi:\t192\nXcursor.size:\t48\n"));
        assertEquals(2.0, reading.factor, 0.001);
        assertEquals("Xft.dpi", reading.source);
    }

    @Test
    public void gnomeIntegerScaleWinsOverMonitorsFile() {
        ScaleReading reading = LinuxUiScale.detect(probe(
                "uint32 2",
                "1.0",
                "<scale>1</scale>",
                null,
                null));
        assertEquals(2.0, reading.factor, 0.001);
        assertTrue(reading.source.contains("scaling-factor"));
    }

    @Test
    public void kdeScaleFactorIsNotScreenScaleFactors() {
        String kde = "[KScreen]\nScaleFactor=2\nScreenScaleFactors=eDP-1=2;HDMI-1=1\n";
        assertEquals(Double.valueOf(2), LinuxUiScale.kdeScaleFactor(kde));
        ScaleReading reading = LinuxUiScale.detect(probe(null, null, null, kde, null));
        assertEquals(2.0, reading.factor, 0.001);
        assertTrue(reading.source.contains("kdeglobals"));
    }

    @Test
    public void parsesGsettingsAndIgnoresBlank() {
        assertEquals(Double.valueOf(0), LinuxUiScale.parseNumber("uint32 0\n"));
        assertEquals(Double.valueOf(1.25), LinuxUiScale.parseNumber("1.25"));
        assertNull(LinuxUiScale.parseNumber(""));
        assertNull(LinuxUiScale.maxMonitorScale("no scales here"));
    }

    private static Probe probe(String scalingFactor, String textFactor, String monitors,
            String kde, String xrdb) {
        return new Probe() {
            @Override
            public String gsettings(String schema, String key) {
                if ("scaling-factor".equals(key)) {
                    return scalingFactor;
                }
                if ("text-scaling-factor".equals(key)) {
                    return textFactor;
                }
                return null;
            }

            @Override
            public String homeFile(String relativePath) {
                if (relativePath.endsWith("monitors.xml")) {
                    return monitors;
                }
                if (relativePath.endsWith("kdeglobals")) {
                    return kde;
                }
                return null;
            }

            @Override
            public String xrdbQuery() {
                return xrdb;
            }
        };
    }
}
