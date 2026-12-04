package net.sf.jaer.graphics;

/**
 * High-pass a 0–1 log-relative event-rate sparkline so a slow baseline (temperature,
 * lighting) does not hide sparse bursts.
 * <p>
 * Subtracts a two-sided moving average (~10% of the trace) and renormalizes
 * positive residuals to 0–1.
 */
public final class SparklineHighpass {

    public static final String PREF_KEY = "AEViewer.sparklineHighpass";

    private SparklineHighpass() {
    }

    /**
     * @param logRelative bins in 0–1, or null
     * @return a new array, {@code logRelative} when too short to filter, or null
     */
    public static float[] apply(float[] logRelative) {
        if (logRelative == null) {
            return null;
        }
        int n = logRelative.length;
        if (n < 8) {
            return logRelative;
        }
        int half = Math.max(4, n / 20);
        double[] prefix = new double[n + 1];
        for (int i = 0; i < n; i++) {
            prefix[i + 1] = prefix[i] + logRelative[i];
        }
        float[] out = new float[n];
        float max = 0f;
        for (int i = 0; i < n; i++) {
            if (logRelative[i] <= 0f) {
                continue;
            }
            int a = i - half;
            if (a < 0) {
                a = 0;
            }
            int b = i + half;
            if (b >= n) {
                b = n - 1;
            }
            double mean = (prefix[b + 1] - prefix[a]) / (b - a + 1);
            float v = logRelative[i] - (float) mean;
            if (v > 0f) {
                out[i] = v;
                if (v > max) {
                    max = v;
                }
            }
        }
        if (max <= 1e-6f) {
            return out;
        }
        for (int i = 0; i < n; i++) {
            out[i] /= max;
        }
        return out;
    }

    /** Identity when {@code enabled} is false. */
    public static float[] applyIf(boolean enabled, float[] logRelative) {
        return enabled ? apply(logRelative) : logRelative;
    }
}
