package net.sf.jaer.util.avioutput;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;

import org.junit.Test;

import eu.seebetter.ini.chips.davis.DAVIS240C;
import net.sf.jaer.graphics.ChipCanvas;

/**
 * File-preview chips share the live viewer process and must not bind DNN ports.
 */
public class PreviewHeadlessPortsTest {

    @Test
    public void previewChipDoesNotBindDnnPorts() throws Exception {
        ChipCanvas.beginPreviewHeadless();
        DAVIS240C chip;
        try {
            chip = new DAVIS240C();
        } finally {
            ChipCanvas.endPreviewHeadless();
        }
        try {
            assertTrue(chip.isPreviewHeadless());
            assertNull(chip.getRemoteControl());
            DNNOutputViaSharedMemory dnn = DNNOutputViaSharedMemory.find(chip);
            assertTrue("preview chip should still construct the DNN filter", dnn != null);
            dnn.setPublishAps(true);
            dnn.setFilterEnabled(true);
            assertFalse(dnn.isPublisherRunning());
            assertFalse(dnn.isApsPublisherRunning());
            try (ServerSocket dvs = new ServerSocket()) {
                dvs.bind(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"),
                        dnn.getControlPort()));
                assertTrue(dvs.isBound());
            }
            try (ServerSocket aps = new ServerSocket()) {
                aps.bind(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"),
                        dnn.getApsControlPort()));
                assertTrue(aps.isBound());
            }
        } finally {
            chip.cleanup();
        }
    }
}
