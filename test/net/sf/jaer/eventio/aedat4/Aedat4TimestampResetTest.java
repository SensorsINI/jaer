package net.sf.jaer.eventio.aedat4;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.file.Files;

import org.junit.Test;

import com.google.flatbuffers.FlatBufferBuilder;

import ch.unizh.ini.jaer.chip.retina.DVS128;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.OutputEventIterator;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.event.PolarityEvent;
import net.sf.jaer.eventio.aedat4.dv.CompressionType;

/**
 * A timestamp reset inside the first 100 ms row must not stretch that row
 * across the old clock, and an already-written file with that stretch must
 * not drive the playback thumb through the gap.
 */
public class Aedat4TimestampResetTest {

    private static final long BASE_US = 1_700_000_000_000_000L;

    @Test
    public void clampedPacketEndStopsAtTheNextPacket() {
        assertEquals(3_637_000L, Aedat4FileInputStream.clampedPacketEndUs(0L, 34_210_187L, 3_637_000L));
        assertEquals(100_000L, Aedat4FileInputStream.clampedPacketEndUs(0L, 100_000L, 100_050L));
    }

    @Test
    public void resetBeforeFirstPacketDropsTheOldClock() throws Exception {
        File file = File.createTempFile("jaer-ts-reset-drop", ".aedat4");
        DVS128 chip = new DVS128();
        try {
            try (Aedat4FileOutputStream out = new Aedat4FileOutputStream(
                    file, chip, CompressionType.NONE, BASE_US)) {
                out.writeBundle(bundle(join(ramp(34_000_000, 30, 1), ramp(0, 40, 1_000))));
            }
            Aedat4FileInputStream in = new Aedat4FileInputStream(file, chip);
            try {
                assertEquals(40L, in.size());
                assertTrue(in.getDurationUsLong() < 1_000_000L);
                assertEquals(0, in.getTimesliceScanPacketCount());
            } finally {
                in.close();
            }
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    /**
     * DAVIS readout steps backward by milliseconds without a clock reset.
     * Those events stay in the file. A 1 ms threshold used to drop the open row.
     */
    @Test
    public void smallBackwardStepIsNotAReset() throws Exception {
        File file = File.createTempFile("jaer-ts-jitter", ".aedat4");
        DVS128 chip = new DVS128();
        // 40 ms, then 30 ms backward, then forward again. All inside one 100 ms row.
        int[] ts = {0, 10_000, 40_000, 10_000, 50_000, 80_000};
        try {
            try (Aedat4FileOutputStream out = new Aedat4FileOutputStream(
                    file, chip, CompressionType.NONE, BASE_US)) {
                out.writeBundle(bundle(ts));
            }
            Aedat4FileInputStream in = new Aedat4FileInputStream(file, chip);
            try {
                assertEquals(ts.length, in.size());
                assertTrue(in.getDurationUsLong() < Aedat4FileOutputStream.TIMESTAMP_BACKWARD_BREAK_US);
                assertTrue(in.getDurationUsLong() >= 80_000L);
            } finally {
                in.close();
            }
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test
    public void resetAfterACommittedPacketClosesTheOpenRow() throws Exception {
        File file = File.createTempFile("jaer-ts-reset-flush", ".aedat4");
        DVS128 chip = new DVS128();
        try {
            try (Aedat4FileOutputStream out = new Aedat4FileOutputStream(
                    file, chip, CompressionType.NONE, BASE_US)) {
                out.writeBundle(bundle(join(ramp(34_000_000, 150, 1_000), ramp(0, 21, 1_000))));
            }
            Aedat4FileInputStream in = new Aedat4FileInputStream(file, chip);
            try {
                // The 21 events on the new clock are a backward tail and are not played.
                // The 50 events still on the old clock must stay (they were closed into
                // their own packet). Gluing them to the reset would drop those too.
                assertEquals(150L, in.size());
                assertTrue(in.getDurationUsLong() < 1_000_000L);
                assertEquals(0, in.getTimesliceScanPacketCount());
            } finally {
                in.close();
            }
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    /**
     * USB timestamp zero sets the live packet's {@code size} to 0 after the
     * writer has snapshotted it. {@code getEvent} then throws. The slice is
     * dropped and the file stays valid.
     */
    @Test
    public void rewindDuringWriteDropsTheSlice() throws Exception {
        File file = File.createTempFile("jaer-live-rewind", ".aedat4");
        DVS128 chip = new DVS128();
        EventPacket<PolarityEvent> packet = new EventPacket<>(PolarityEvent.class);
        OutputEventIterator<PolarityEvent> outItr = packet.outputIterator();
        for (int i = 0; i < 100; i++) {
            PolarityEvent e = outItr.nextOutput();
            e.timestamp = i;
            e.x = 1;
            e.y = 2;
            e.setPolarity(PolarityEvent.Polarity.On);
        }
        PacketBundle bundle = new PacketBundle();
        bundle.add(packet);
        Aedat4FileOutputStream.beforeEventCopy = () -> packet.size = 0;
        try {
            try (Aedat4FileOutputStream out = new Aedat4FileOutputStream(
                    file, chip, CompressionType.NONE, BASE_US)) {
                out.writeBundle(bundle);
                Aedat4FileOutputStream.beforeEventCopy = null;
                packet.size = 100;
                out.writeBundle(bundle);
            }
            Aedat4FileInputStream in = new Aedat4FileInputStream(file, chip);
            try {
                assertEquals(100L, in.size());
            } finally {
                in.close();
            }
        } finally {
            Aedat4FileOutputStream.beforeEventCopy = null;
            Files.deleteIfExists(file.toPath());
        }
    }

    @Test
    public void playbackThumbIgnoresAResetGluedIntoOnePacket() throws Exception {
        File file = File.createTempFile("jaer-ts-reset-thumb", ".aedat4");
        DVS128 chip = new DVS128();
        try {
            try (Aedat4FileOutputStream out = new Aedat4FileOutputStream(
                    file, chip, CompressionType.NONE, BASE_US)) {
                out.writeCopiedPacket(0, payload(100), 100, BASE_US, BASE_US + 34_210_187L);
                out.writeCopiedPacket(0, payload(10), 10, BASE_US + 3_637_000L, BASE_US + 3_700_000L);
                out.writeCopiedPacket(0, payload(10), 10, BASE_US + 4_000_000L, BASE_US + 64_000_000L);
            }
            Aedat4FileInputStream in = new Aedat4FileInputStream(file, chip);
            try {
                assertEquals(64_000_000L, in.getDurationUsLong());
                in.position(50);
                float frac = in.getFractionalTimePosition();
                assertTrue("thumb fraction " + frac, frac < 0.08f);
                assertTrue("thumb fraction " + frac, frac > 0.01f);
            } finally {
                in.close();
            }
        } finally {
            Files.deleteIfExists(file.toPath());
        }
    }

    private static byte[] payload(int n) {
        long[] ts = new long[n];
        short[] x = new short[n];
        short[] y = new short[n];
        boolean[] on = new boolean[n];
        for (int i = 0; i < n; i++) {
            ts[i] = BASE_US + i;
            on[i] = true;
        }
        FlatBufferBuilder builder = new FlatBufferBuilder(n * 16 + 64);
        int vector = net.sf.jaer.eventio.aedat4.dv.EventPacket.createElementsVector(builder, ts, x, y, on, n);
        int root = net.sf.jaer.eventio.aedat4.dv.EventPacket.createEventPacket(builder, vector);
        builder.finishSizePrefixed(root, "EVTS");
        return builder.sizedByteArray();
    }

    private static PacketBundle bundle(int[] timestamps) {
        PacketBundle bundle = new PacketBundle();
        EventPacket<PolarityEvent> packet = new EventPacket<>(PolarityEvent.class);
        OutputEventIterator<PolarityEvent> out = packet.outputIterator();
        for (int t : timestamps) {
            PolarityEvent e = out.nextOutput();
            e.timestamp = t;
            e.x = 1;
            e.y = 2;
            e.setPolarity(PolarityEvent.Polarity.On);
        }
        bundle.add(packet);
        return bundle;
    }

    /** {@code n} timestamps at {@code originUs + i * stepUs}. */
    private static int[] ramp(int originUs, int n, int stepUs) {
        int[] ts = new int[n];
        for (int i = 0; i < n; i++) {
            ts[i] = originUs + i * stepUs;
        }
        return ts;
    }

    private static int[] join(int[] prefix, int[] rest) {
        int[] all = new int[prefix.length + rest.length];
        System.arraycopy(prefix, 0, all, 0, prefix.length);
        System.arraycopy(rest, 0, all, prefix.length, rest.length);
        return all;
    }
}
