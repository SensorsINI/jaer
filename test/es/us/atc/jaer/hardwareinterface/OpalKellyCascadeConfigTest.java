package es.us.atc.jaer.hardwareinterface;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import org.junit.Test;

public class OpalKellyCascadeConfigTest {
    private static String entries(int count) {
        StringBuilder json = new StringBuilder("{\"formatVersion\":1,\"filters\":[");
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"index\":").append(i)
                    .append(",\"idealCutoffHz\":100.5,\"realCutoffHz\":100.4,\"errorPercent\":0.1")
                    .append(",\"freqDiv\":4,\"spikesDivFb\":31921,\"spikesDivOut\":31921,\"spikesDivBpf\":8229}");
        }
        return json.append("]}").toString();
    }

    @Test
    public void parsesAllFilters() throws Exception {
        List<Integer> values = OpalKellyFX3Monitor.parseCascadeFilterParams(entries(65));
        assertEquals(260, values.size());
        assertEquals(List.of(4, 31921, 31921, 8229), values.subList(0, 4));
    }

    @Test
    public void bundledConfigurationParses() throws Exception {
        try (InputStream input = OpalKellyFX3Monitor.class.getResourceAsStream("CFBank_64_20_22000.json")) {
            assertNotNull(input);
            List<Integer> values = OpalKellyFX3Monitor.parseCascadeFilterParams(
                    new String(input.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(260, values.size());
            assertEquals(List.of(4, 31921, 31921, 8229), values.subList(0, 4));
        }
    }

    @Test
    public void rejectsIncorrectFilterCount() {
        assertThrows(HardwareInterfaceException.class,
                () -> OpalKellyFX3Monitor.parseCascadeFilterParams(entries(64)));
        assertThrows(HardwareInterfaceException.class,
                () -> OpalKellyFX3Monitor.parseCascadeFilterParams(entries(66)));
    }

    @Test
    public void rejectsMalformedJson() {
        assertThrows(HardwareInterfaceException.class,
                () -> OpalKellyFX3Monitor.parseCascadeFilterParams("{"));
    }

    @Test
    public void rejectsValuesOutsideRegisterWidth() {
        String invalid = entries(65).replaceFirst("\"freqDiv\":4", "\"freqDiv\":65536");
        assertThrows(HardwareInterfaceException.class,
                () -> OpalKellyFX3Monitor.parseCascadeFilterParams(invalid));
    }

    @Test
    public void rejectsFractionalRegisterValuesAndUnsupportedVersions() {
        String fractional = entries(65).replaceFirst("\"freqDiv\":4", "\"freqDiv\":4.5");
        assertThrows(HardwareInterfaceException.class,
                () -> OpalKellyFX3Monitor.parseCascadeFilterParams(fractional));
        String unsupported = entries(65).replace("\"formatVersion\":1", "\"formatVersion\":2");
        assertThrows(HardwareInterfaceException.class,
                () -> OpalKellyFX3Monitor.parseCascadeFilterParams(unsupported));
    }
}
