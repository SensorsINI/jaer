package net.sf.jaer.hardwareinterface;

import java.util.Locale;
import java.util.logging.Logger;
import java.util.prefs.Preferences;
import net.sf.jaer.JaerConstants;

/**
 * Device microseconds that elapse during one host microsecond, per camera model.
 *
 * <p>{@link #FACTORY_DEVICE_US_PER_HOST_US} is 1: the device clock matches the
 * computer, and timestamps are left unchanged. A factor above 1 means the device
 * clock runs fast. Host time is device time divided by {@code deviceUsPerHostUs}.
 *
 * <p>The value is one preference per model, not per serial number:
 * {@code jaer/hardware/timestampDrift/<model>/deviceUsPerHostUs}. The model node
 * holds only that key. A {@code PreferenceChangeListener} on the node therefore
 * hears this factor alone. Java preferences cannot filter a listener by key, so
 * parsers do not register their own listeners. Each parser keeps a
 * {@link Correction} and copies the factor into that local field when
 * {@link #generation(Model)} changes.
 */
public final class DeviceTimestampDrift {

    /**
     * Device microseconds per host microsecond. 1 leaves timestamps unchanged.
     * Greater than 1 means the device clock runs fast.
     */
    public static final double FACTORY_DEVICE_US_PER_HOST_US = 1.0;

    /** Preference key. The value is device microseconds per host microsecond. */
    public static final String PREF_KEY_DEVICE_US_PER_HOST_US = "deviceUsPerHostUs";

    private static final Logger log = Logger.getLogger("net.sf.jaer");
    private static final Slot[] SLOTS = new Slot[Model.values().length];

    /** Camera family. The preference is for the model, not a serial number. */
    public enum Model {
        DAVIS("DAVIS"),
        DVXPLORER("DVXplorer"),
        DVS128("DVS128"),
        NRV("NRV"),
        PROPHESEE("Prophesee"),
        COCHLEA("Cochlea");

        private final String prefsName;

        Model(String prefsName) {
            this.prefsName = prefsName;
        }

        /** Node name under {@code jaer/hardware/timestampDrift}. */
        public String prefsName() {
            return prefsName;
        }

        public String displayName() {
            return prefsName;
        }
    }

    private DeviceTimestampDrift() {
    }

    /** Current factor. The factory value until a measurement is stored. */
    public static double deviceUsPerHostUs(Model model) {
        return slot(model).deviceUsPerHostUs;
    }

    /** True after {@link #store(Model, double)} or when the preference key already exists. */
    public static boolean isStored(Model model) {
        return slot(model).stored;
    }

    /**
     * Bumps when the model's factor changes. Parsers copy the factor into a local
     * field when this differs from the generation they last read.
     */
    public static int generation(Model model) {
        return slot(model).generation;
    }

    /**
     * Absolute factor to store from a fit of timestamps that already include the
     * current factor. A flat recorded line (fitted scale 1) keeps the current factor.
     * Returns NaN when either scale is not usable.
     */
    public static double factorToStore(double fittedRecordedUsPerHostUs, double currentDeviceUsPerHostUs) {
        if (!isUsableScale(fittedRecordedUsPerHostUs) || !isUsableScale(currentDeviceUsPerHostUs)) {
            return Double.NaN;
        }
        return fittedRecordedUsPerHostUs * currentDeviceUsPerHostUs;
    }

    /**
     * Save the measured factor for this model. The factor is device microseconds
     * per host microsecond. Returns false when it is not finite or not in
     * {@code [0.5, 1.5]}.
     */
    public static boolean store(Model model, double deviceUsPerHostUs) {
        if (model == null || !isUsableScale(deviceUsPerHostUs)) {
            return false;
        }
        Slot slot = slot(model);
        slot.node.putDouble(PREF_KEY_DEVICE_US_PER_HOST_US, deviceUsPerHostUs);
        apply(slot, deviceUsPerHostUs, true);
        log.info(String.format(Locale.ROOT,
                "Stored %s %s = %.8f (device µs per host µs; factory %.1f). "
                        + "hostTime = deviceTime / this factor.",
                model.displayName(), PREF_KEY_DEVICE_US_PER_HOST_US, deviceUsPerHostUs,
                FACTORY_DEVICE_US_PER_HOST_US));
        return true;
    }

    /**
     * Remove the stored factor for this model. The next packets use the factory
     * value 1. Returns false when there is no model or nothing is stored.
     * One preference per model, not per serial number.
     */
    public static boolean erase(Model model) {
        if (model == null) {
            return false;
        }
        Slot slot = slot(model);
        if (!slot.stored) {
            return false;
        }
        double previous = slot.deviceUsPerHostUs;
        slot.node.remove(PREF_KEY_DEVICE_US_PER_HOST_US);
        // The preference listener applies the factory value. If it did not, apply it here.
        if (slot.stored) {
            apply(slot, FACTORY_DEVICE_US_PER_HOST_US, false);
        }
        log.info(String.format(Locale.ROOT,
                "Erased %s %s (was %.8f). Factory %.1f. hostTime = deviceTime.",
                model.displayName(), PREF_KEY_DEVICE_US_PER_HOST_US, previous,
                FACTORY_DEVICE_US_PER_HOST_US));
        return true;
    }

    /** Finite and inside the range a crystal measurement can have. */
    public static boolean isUsableScale(double deviceUsPerHostUs) {
        return Double.isFinite(deviceUsPerHostUs)
                && deviceUsPerHostUs >= 0.5
                && deviceUsPerHostUs <= 1.5;
    }

    /**
     * Host microseconds for a device timestamp. Identity when the factor is 1
     * or not usable.
     */
    public static long hostUs(long deviceUs, double deviceUsPerHostUs) {
        if (!isUsableScale(deviceUsPerHostUs) || deviceUsPerHostUs == 1.0d) {
            return deviceUs;
        }
        return Math.round(deviceUs / deviceUsPerHostUs);
    }

    /**
     * Device microseconds recovered from a host timestamp that was already
     * divided by this model's factor.
     */
    public static long toDeviceUs(Model model, long hostUs) {
        double scale = deviceUsPerHostUs(model);
        if (!isUsableScale(scale) || scale == 1.0d) {
            return hostUs;
        }
        return Math.round(hostUs * scale);
    }

    /**
     * In-memory update used by the numeric check. Does not write preferences.
     */
    public static void replaceCachedScaleForTest(Model model, double deviceUsPerHostUs, boolean stored) {
        Slot slot = slot(model);
        slot.deviceUsPerHostUs = deviceUsPerHostUs;
        slot.stored = stored;
        slot.generation++;
    }

    /** Direction of the factor, and that a parser field follows a generation change. */
    public static void selfCheck() {
        Model model = Model.NRV;
        Correction correction = new Correction(model);
        double saved = deviceUsPerHostUs(model);
        boolean savedStored = isStored(model);
        try {
            if (hostUs(1_000_000L, 1.0d) != 1_000_000L) {
                throw new AssertionError("factory factor must leave the timestamp unchanged");
            }
            long fastHost = hostUs(1_000_000L, 1.000033d);
            if (fastHost >= 1_000_000L) {
                throw new AssertionError("a fast device clock must map to a smaller host timestamp, got " + fastHost);
            }
            long slowHost = hostUs(1_000_000L, 0.999967d);
            if (slowHost <= 1_000_000L) {
                throw new AssertionError("a slow device clock must map to a larger host timestamp, got " + slowHost);
            }
            if (hostUs(50L, 0.0d) != 50L) {
                throw new AssertionError("an unusable factor must leave the timestamp unchanged");
            }
            replaceCachedScaleForTest(model, 1.000033d, true);
            if (Math.abs(correction.deviceUsPerHostUs() - 1.000033d) > 1e-12) {
                throw new AssertionError("parser field did not follow the new factor");
            }
            if (!correction.isStored()) {
                throw new AssertionError("stored flag did not follow");
            }
            int host = correction.toHostUs(1_000_000);
            if (host >= 1_000_000) {
                throw new AssertionError("parser host timestamp " + host);
            }
            long device = toDeviceUs(model, host);
            if (Math.abs(device - 1_000_000L) > 1L) {
                throw new AssertionError("round trip " + device);
            }
            double kept = factorToStore(1.0d, 1.000033d);
            if (Math.abs(kept - 1.000033d) > 1e-12) {
                throw new AssertionError("a flat recorded fit must keep the stored factor, got " + kept);
            }
            double updated = factorToStore(1.000010d / 1.000033d, 1.000033d);
            if (Math.abs(updated - 1.000010d) > 1e-9) {
                throw new AssertionError("store must replace the factor with the new crystal rate, got " + updated);
            }
            if (!isUsableScale(FACTORY_DEVICE_US_PER_HOST_US) || isUsableScale(2.0d)) {
                throw new AssertionError("scale range");
            }
            assertEraseRestoresFactory();
        } finally {
            replaceCachedScaleForTest(model, saved, savedStored);
        }
    }

    /** Store then erase, and put the previous preference back. */
    private static void assertEraseRestoresFactory() {
        Model model = Model.COCHLEA;
        Slot slot = slot(model);
        String saved = slot.node.get(PREF_KEY_DEVICE_US_PER_HOST_US, null);
        try {
            if (!store(model, 1.000021d) || !isStored(model)) {
                throw new AssertionError("store before erase failed");
            }
            if (!erase(model)) {
                throw new AssertionError("erase did not remove a stored factor");
            }
            if (isStored(model) || Math.abs(deviceUsPerHostUs(model) - FACTORY_DEVICE_US_PER_HOST_US) > 1e-15) {
                throw new AssertionError("factory factor was not restored");
            }
            if (erase(model)) {
                throw new AssertionError("erase with no stored factor should do nothing");
            }
        } finally {
            if (saved == null) {
                if (slot.node.get(PREF_KEY_DEVICE_US_PER_HOST_US, null) != null) {
                    slot.node.remove(PREF_KEY_DEVICE_US_PER_HOST_US);
                }
            } else {
                slot.node.put(PREF_KEY_DEVICE_US_PER_HOST_US, saved);
            }
        }
    }

    public static void main(String[] args) {
        selfCheck();
        System.out.println("self-check ok");
    }

    private static void apply(Slot slot, double scale, boolean stored) {
        slot.deviceUsPerHostUs = scale;
        slot.stored = stored;
        slot.generation++;
    }

    private static Slot slot(Model model) {
        int index = model.ordinal();
        Slot existing = SLOTS[index];
        if (existing != null) {
            return existing;
        }
        synchronized (DeviceTimestampDrift.class) {
            if (SLOTS[index] == null) {
                SLOTS[index] = new Slot(model);
            }
            return SLOTS[index];
        }
    }

    private static Double parseScale(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            double value = Double.parseDouble(raw);
            if (!isUsableScale(value)) {
                return null;
            }
            return value;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /**
     * Local copy of one model's factor. The USB parser reads this field.
     * {@link #deviceUsPerHostUs()} copies the shared value when the generation changes.
     */
    public static final class Correction {
        private final Model model;
        private double deviceUsPerHostUs = FACTORY_DEVICE_US_PER_HOST_US;
        private boolean stored;
        private int generation = Integer.MIN_VALUE;

        public Correction(Model model) {
            this.model = model;
            refresh();
        }

        /** Device microseconds per host microsecond. */
        public double deviceUsPerHostUs() {
            refresh();
            return deviceUsPerHostUs;
        }

        public boolean isStored() {
            refresh();
            return stored;
        }

        public int toHostUs(int deviceUs) {
            long host = hostUs(deviceUs, deviceUsPerHostUs());
            if (host > Integer.MAX_VALUE) {
                return Integer.MAX_VALUE;
            }
            if (host < Integer.MIN_VALUE) {
                return Integer.MIN_VALUE;
            }
            return (int) host;
        }

        public long toHostUs(long deviceUs) {
            return hostUs(deviceUs, deviceUsPerHostUs());
        }

        private void refresh() {
            int current = DeviceTimestampDrift.generation(model);
            if (current == generation) {
                return;
            }
            deviceUsPerHostUs = DeviceTimestampDrift.deviceUsPerHostUs(model);
            stored = DeviceTimestampDrift.isStored(model);
            generation = current;
        }
    }

    private static final class Slot {
        final Preferences node;
        volatile double deviceUsPerHostUs = FACTORY_DEVICE_US_PER_HOST_US;
        volatile boolean stored;
        volatile int generation;

        Slot(Model model) {
            node = JaerConstants.PREFS_ROOT_HARDWARE.node("timestampDrift").node(model.prefsName());
            String raw = node.get(PREF_KEY_DEVICE_US_PER_HOST_US, null);
            if (raw == null) {
                deviceUsPerHostUs = FACTORY_DEVICE_US_PER_HOST_US;
                stored = false;
            } else {
                Double parsed = parseScale(raw);
                if (parsed == null) {
                    log.warning("Ignoring " + model.displayName() + " " + PREF_KEY_DEVICE_US_PER_HOST_US
                            + "=" + raw + "; using the factory " + FACTORY_DEVICE_US_PER_HOST_US);
                    deviceUsPerHostUs = FACTORY_DEVICE_US_PER_HOST_US;
                    stored = false;
                } else {
                    deviceUsPerHostUs = parsed;
                    stored = true;
                }
            }
            node.addPreferenceChangeListener(evt -> {
                if (!PREF_KEY_DEVICE_US_PER_HOST_US.equals(evt.getKey())) {
                    return;
                }
                String value = evt.getNewValue();
                if (value == null) {
                    apply(this, FACTORY_DEVICE_US_PER_HOST_US, false);
                    return;
                }
                Double parsed = parseScale(value);
                if (parsed == null) {
                    log.warning("Ignoring " + model.displayName() + " " + PREF_KEY_DEVICE_US_PER_HOST_US
                            + "=" + value);
                    return;
                }
                apply(this, parsed, true);
            });
        }
    }
}
