package net.sf.jaer.graphics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SparklineHighpassTest {

    @Test
    public void slowRampIsSuppressedRelativeToABurst() {
        int n = 256;
        float[] ramp = new float[n];
        for (int i = 0; i < n; i++) {
            ramp[i] = i / (float) (n - 1);
        }
        ramp[80] = 1f;
        ramp[81] = 1f;
        float[] hp = SparklineHighpass.apply(ramp);
        float burst = Math.max(hp[80], hp[81]);
        float midRamp = hp[200];
        assertTrue("burst should be near 1, was " + burst, burst > 0.8f);
        assertTrue("slow ramp should be low, was " + midRamp, midRamp < 0.25f);
    }

    @Test
    public void applyIfFalseIsIdentity() {
        float[] in = {0.1f, 0.2f, 0.9f};
        assertEquals(in, SparklineHighpass.applyIf(false, in));
    }
}
