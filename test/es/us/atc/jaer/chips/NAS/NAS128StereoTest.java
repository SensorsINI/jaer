package es.us.atc.jaer.chips.NAS;

import static org.junit.Assert.assertEquals;

import ch.unizh.ini.jaer.chip.cochlea.BinauralCochleaEvent.Ear;
import ch.unizh.ini.jaer.chip.cochlea.CochleaAMSEvent;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.OutputEventIterator;
import org.junit.Test;

public class NAS128StereoTest {
    @Test
    public void decodesEarAndChannelIndependentlyOfPolarityAndPort() {
        NAS128Stereo chip = new NAS128Stereo();
        NAS128Stereo.Extractor extractor = chip.new Extractor(chip);
        for (int port : new int[]{0, 0x40000000, 0x80000000}) {
            for (int ear = 0; ear < 2; ear++) {
                for (int polarity = 0; polarity < 2; polarity++) {
                    int address = port | (ear << 7) | (37 << 1) | polarity;
                    CochleaAMSEvent event = new CochleaAMSEvent();
                    event.type = extractor.getTypeFromAddress(address);
                    assertEquals(37, extractor.getXFromAddress(address));
                    assertEquals(ear == 0 ? Ear.LEFT : Ear.RIGHT, event.getEar());
                    assertEquals(ear * 64 + 37, NAS128Stereo.displayChannel(address));
                }
            }
        }
    }

    @Test
    public void subsamplingAcceptsEmptyAndExactMultiples() {
        NAS128Stereo chip = new NAS128Stereo();
        NAS128Stereo.Extractor extractor = chip.new Extractor(chip);
        extractor.setSubsampleThresholdEventCount(10);
        boolean original = chip.isSubSamplingEnabled();
        try {
            chip.setSubSamplingEnabled(true);
            for (int count : new int[]{0, 10, 20, 25}) {
                AEPacketRaw input = new AEPacketRaw(count);
                input.setNumEvents(count);
                EventPacket<CochleaAMSEvent> output = new EventPacket<>(CochleaAMSEvent.class);
                extractor.extractPacket(input, output);
                assertEquals(count == 0 ? 0 : 10, output.getSize());
            }
        } finally {
            chip.setSubSamplingEnabled(original);
        }
    }

    @Test
    public void histogramKeepsReversePlaybackAndPortAddressesInBounds() {
        EventPacket<CochleaAMSEvent> packet = new EventPacket<>(CochleaAMSEvent.class);
        OutputEventIterator<CochleaAMSEvent> output = packet.outputIterator();
        CochleaAMSEvent first = output.nextOutput();
        first.timestamp = 1000;
        first.address = 0x40000002;
        CochleaAMSEvent last = output.nextOutput();
        last.timestamp = 900;
        last.address = 0x80000082;
        float[][] histogram = SonoGramDisplayMethod.buildHistogram(packet, 100, 128);
        assertEquals(1f, histogram[0][1], 0);
        assertEquals(1f, histogram[99][65], 0);
    }
}
