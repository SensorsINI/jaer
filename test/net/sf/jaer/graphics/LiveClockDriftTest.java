package net.sf.jaer.graphics;

import org.junit.Test;

/** Device-versus-computer clock fit. No camera. */
public class LiveClockDriftTest {

    @Test
    public void selfCheckRecoversScaleAndReset() {
        LiveClockDrift.selfCheck();
    }
}
