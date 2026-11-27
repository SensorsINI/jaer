package net.sf.jaer.biasgen;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

/**
 * File → Save on the hardware configuration panel must not replace an NRV
 * {@code .txt} register script with jAER preferences XML.
 */
public class BiasgenFrameNrvSaveTest {

    @Test
    public void nrvTextScriptIsRecognized() {
        assertTrue(BiasgenFrame.isNrvSettingsTextFile(new File("deviceSettings/NRV/Delta_10_2000FPS.txt")));
        assertTrue(BiasgenFrame.isNrvSettingsTextFile(new File("S5KRC1S_300_CX3.TXT")));
        assertFalse(BiasgenFrame.isNrvSettingsTextFile(new File("biases.xml")));
        assertFalse(BiasgenFrame.isNrvSettingsTextFile(new File("notes.txt.bak")));
        assertFalse(BiasgenFrame.isNrvSettingsTextFile(null));
    }

    @Test
    public void saveRefusesToOverwriteNrvTextAndLeavesBytes() throws Exception {
        File dir = Files.createTempDirectory("nrv-save-guard").toFile();
        File script = new File(dir, "Delta_10_2000FPS.txt");
        String original = "20:300c=00\n";
        Files.writeString(script.toPath(), original, StandardCharsets.US_ASCII);

        IOException ex = assertThrows(java.io.IOException.class,
                () -> BiasgenFrame.rejectNrvTextOverwrite(script));
        assertTrue(ex.getMessage().contains("Delta_10_2000FPS.txt"));
        assertEquals(original, Files.readString(script.toPath(), StandardCharsets.US_ASCII));
    }
}
