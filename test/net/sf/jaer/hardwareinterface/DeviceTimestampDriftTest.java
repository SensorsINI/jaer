package net.sf.jaer.hardwareinterface;

import org.junit.Test;

/** Tick-factor direction and the parser field that follows a stored value. No camera. */
public class DeviceTimestampDriftTest {

    @Test
    public void selfCheckFactorDirectionAndParserField() {
        DeviceTimestampDrift.selfCheck();
    }
}
