package net.sf.jaer.util.avioutput;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.ServerSocket;

import org.junit.Test;

import eu.seebetter.ini.chips.davis.DAVIS240C;
import net.sf.jaer.event.FramePacket;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.event.TypedDataPacket;
import net.sf.jaer.eventio.aedat4.Aedat4FileInputStream;

/**
 * Plays one grayscale frame from a DAVIS240C recording through the APS mmap publisher.
 */
public class ApsSharedMemoryPlaybackTest {

    @Test
    public void oneRecordedFrameIsPublished() throws Exception {
        File file = new File("jaerSampleData/DAVIS240C 2016  Tobi juggling.aedat4");
        assertTrue("missing " + file.getPath(), file.isFile());
        DAVIS240C chip = new DAVIS240C();
        FramePacket frame;
        Aedat4FileInputStream in = new Aedat4FileInputStream(file, chip);
        try {
            frame = firstGrayscaleFrame(in);
        } finally {
            in.close();
        }
        assertTrue("recording has no grayscale frame", frame != null);

        DNNOutputViaSharedMemory dnn = new DNNOutputViaSharedMemory(chip);
        String oldMmap = dnn.getMmapPath();
        int oldPort = dnn.getControlPort();
        String oldAps = dnn.getApsMmapPath();
        int oldApsPort = dnn.getApsControlPort();
        boolean oldPublish = dnn.isPublishAps();
        boolean oldDelete = dnn.isDeleteMmapOnCleanup();
        File apsFile = new File(net.sf.jaer.util.JaerTmpdir.get(), "aps-playback-check.mmap");
        try {
            dnn.setDeleteMmapOnCleanup(false);
            dnn.setMmapPath(new File(net.sf.jaer.util.JaerTmpdir.get(), "aps-playback-dvs.mmap").getAbsolutePath());
            dnn.setApsMmapPath(apsFile.getAbsolutePath());
            dnn.setControlPort(freePort());
            dnn.setApsControlPort(freePort());
            dnn.setPublishAps(true);
            dnn.processFrame(frame);

            int width = frame.getWidth();
            int height = frame.getHeight();
            long timestampUs = frame.getLastTimestampUs();
            int slot = 1; // first seq is 1, and seq & 1 selects the slot
            int slotSize = DNNOutputViaSharedMemory.slotSizeU16(width, height);
            try (RandomAccessFile raf = new RandomAccessFile(apsFile, "r")) {
                raf.seek((long) slot * slotSize);
                byte[] magic = new byte[4];
                raf.readFully(magic);
                assertEquals("JAER", new String(magic, java.nio.charset.StandardCharsets.US_ASCII));
                raf.seek((long) slot * slotSize + 26);
                int dtype = Short.toUnsignedInt(Short.reverseBytes(raf.readShort()));
                assertEquals(DNNOutputViaSharedMemory.DTYPE_U16, dtype);
            }
            System.out.println("APS " + width + "x" + height + " timestamp_us=" + timestampUs
                    + " mmap=" + apsFile.getAbsolutePath());
            assertTrue(width > 1 && height > 1);
            assertTrue(timestampUs != 0);
        } finally {
            dnn.setFilterEnabled(false);
            dnn.setPublishAps(oldPublish);
            dnn.setDeleteMmapOnCleanup(oldDelete);
            dnn.setMmapPath(oldMmap);
            dnn.setControlPort(oldPort);
            dnn.setApsMmapPath(oldAps);
            dnn.setApsControlPort(oldApsPort);
        }
    }

    private static FramePacket firstGrayscaleFrame(Aedat4FileInputStream in) throws IOException {
        if (!in.hasFramePackets()) {
            return null;
        }
        for (int i = 0; i < 400; i++) {
            try {
                in.readPacketByTime(100_000);
            } catch (EOFException e) {
                return null;
            }
            if (!in.hasPendingTypedPackets()) {
                continue;
            }
            PacketBundle bundle = new PacketBundle();
            in.appendTypedPackets(bundle);
            for (TypedDataPacket packet : bundle.snapshot()) {
                if (packet instanceof FramePacket candidate
                        && candidate.getColorMode() == FramePacket.ColorMode.GRAYSCALE
                        && candidate.getWidth() > 0
                        && candidate.getPixels() != null) {
                    return candidate;
                }
            }
        }
        return null;
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
