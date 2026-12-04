package nrv.usb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

/**
 * File → Save must persist the live event-threshold registers, not a preferences XML
 * that still points at the shipped preset.
 */
public class NRVSettingsParserTest {

    @Test
    public void writeThenParseKeepsRaisedThreshold() throws Exception {
        List<NRVRegisterSetting> settings = new ArrayList<>();
        settings.add(new NRVRegisterSetting(0x20, 0x0166, 0x0F, "REG_DIV_BCM_BOT_UNIT_AMP"));
        settings.add(new NRVRegisterSetting(0x20, 0x0167, 0x03, "REG_DIV_BCM_BOT_UNIT_ON"));
        settings.add(new NRVRegisterSetting(0x20, 0x0168, 0x2A, "REG_DIV_BCM_BOT_UNIT_nOFF"));
        settings.add(NRVRegisterSetting.waitSetting(5, "settle"));

        File dir = Files.createTempDirectory("nrv-settings-write").toFile();
        File script = new File(dir, "Delta10.txt");
        NRVSettingsParser.writeFile(script, settings, "raised threshold");

        assertTrue(NRVSettingsParser.isJaerSavedFile(script));
        String text = Files.readString(script.toPath(), StandardCharsets.UTF_8);
        assertTrue(text.contains(NRVSettingsParser.JAER_SAVED_HEADER));
        assertTrue(text.contains("20:0167=03"));
        assertTrue(text.contains("20:0168=2A"));

        NRVSettingsParser.ParseResult parsed = NRVSettingsParser.parseFile(script);
        assertEquals("raised threshold", parsed.getDescription());
        assertEquals(4, parsed.getSettings().size());
        assertEquals(0x03, valueAt(parsed, 0x0167));
        assertEquals(0x2A, valueAt(parsed, 0x0168));
        assertEquals(0x0F, valueAt(parsed, 0x0166));
        NRVRegisterSetting wait = parsed.getSettings().get(3);
        assertTrue(wait.isWait());
        assertEquals(5, wait.getValue());
    }

    @Test
    public void shippedPresetIsNotTreatedAsJaerSave() throws Exception {
        File dir = Files.createTempDirectory("nrv-settings-factory").toFile();
        File script = new File(dir, "Delta_10_2000FPS.txt");
        Files.writeString(script.toPath(),
                NRVSettingsParser.VERSION_HEADER + "\n//@ Description S5KRC1S\n20:0167=07\n",
                StandardCharsets.US_ASCII);
        assertFalse(NRVSettingsParser.isJaerSavedFile(script));
        assertFalse(NRVSettingsParser.isJaerSavedFile(null));
        assertFalse(NRVSettingsParser.isJaerSavedFile(new File(dir, "missing.txt")));
    }

    private static int valueAt(NRVSettingsParser.ParseResult parsed, int addr) {
        for (NRVRegisterSetting setting : parsed.getSettings()) {
            if (!setting.isWait() && setting.getRegAddr() == addr) {
                return setting.getValue() & 0xff;
            }
        }
        return -1;
    }
}
